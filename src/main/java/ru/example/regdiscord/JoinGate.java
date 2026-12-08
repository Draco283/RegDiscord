package ru.example.regdiscord;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

public final class JoinGate implements Listener {

    private enum Stage {
        REGISTER,
        LOGIN,
        LINK
    }

    private static final class Pending {
        private final PlayerConfigurationConnection connection;
        private final Audience audience;
        private final CompletableFuture<Boolean> future = new CompletableFuture<>();
        private volatile Stage stage;

        private Pending(PlayerConfigurationConnection connection, Audience audience, Stage stage) {
            this.connection = connection;
            this.audience = audience;
            this.stage = stage;
        }
    }

    private final Main plugin;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final long timeoutSeconds;

    public JoinGate(Main plugin) {
        this.plugin = plugin;
        this.timeoutSeconds = Math.max(1, plugin.getConfig().getLong("auth.join-timeout-seconds", 300L));
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onConfigure(AsyncPlayerConnectionConfigureEvent event) {
        PlayerConfigurationConnection connection = event.getConnection();
        UUID uuid = connection.getProfile().getId();
        if (uuid == null) {
            connection.disconnect(Component.text("Не удалось определить UUID игрока.", NamedTextColor.RED));
            return;
        }

        Stage stage = plugin.auth().hasAccount(uuid) ? Stage.LOGIN : Stage.REGISTER;
        Pending current = new Pending(connection, connection.getAudience(), stage);
        current.future.completeOnTimeout(false, timeoutSeconds, TimeUnit.SECONDS);

        Pending previous = pending.put(uuid, current);
        if (previous != null) {
            closeQuietly(previous.audience);
            previous.future.complete(false);
        }

        try {
            current.audience.showDialog(stage == Stage.REGISTER
                ? plugin.dialogs().register(null)
                : plugin.dialogs().login(null));
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, "Не удалось показать окно входа", exception);
            closeQuietly(current.audience);
            current.future.complete(false);
        }

        boolean allowed;
        try {
            allowed = current.future.join();
        } catch (CompletionException exception) {
            allowed = false;
        } finally {
            pending.remove(uuid, current);
        }

        if (!allowed) {
            closeQuietly(current.audience);
            if (connection.isConnected()) {
                connection.disconnect(Component.text("Вход не выполнен. Перезайдите на сервер.", NamedTextColor.RED));
            }
        }
    }

    @EventHandler
    public void onCustomClick(PlayerCustomClickEvent event) {
        if (!(event.getCommonConnection() instanceof PlayerConfigurationConnection connection)) {
            return;
        }
        UUID uuid = connection.getProfile().getId();
        if (uuid == null) {
            return;
        }
        Pending current = pending.get(uuid);
        if (current == null || current.connection != connection || current.future.isDone()) {
            return;
        }

        Key identifier = event.getIdentifier();
        if (Dialogs.REGISTER.equals(identifier)) {
            handleRegister(current, uuid, event.getDialogResponseView());
        } else if (Dialogs.LOGIN.equals(identifier)) {
            handleLogin(current, uuid, event.getDialogResponseView());
        } else if (Dialogs.LINK_REFRESH.equals(identifier)) {
            handleRefresh(current, uuid);
        } else if (Dialogs.LINK_CHECK.equals(identifier)) {
            handleCheck(current, uuid);
        }
    }

    @EventHandler
    public void onConnectionClose(PlayerConnectionCloseEvent event) {
        Pending current = pending.get(event.getPlayerUniqueId());
        if (current == null) {
            return;
        }
        boolean sameIp = Objects.equals(
            current.connection.getClientAddress() == null
                ? null
                : current.connection.getClientAddress().getAddress(),
            event.getIpAddress()
        );
        if (!current.connection.isConnected() || sameIp) {
            if (pending.remove(event.getPlayerUniqueId(), current)) {
                current.future.complete(false);
            }
        }
    }

    public boolean linked(UUID uuid) {
        Pending current = pending.get(uuid);
        if (current != null && current.stage == Stage.LINK && !current.future.isDone()) {
            finish(current);
            return true;
        }
        return false;
    }

    public void shutdown() {
        for (Pending current : pending.values()) {
            closeQuietly(current.audience);
            current.future.complete(false);
        }
        pending.clear();
    }

    private void handleRegister(Pending current, UUID uuid, DialogResponseView response) {
        if (current.stage != Stage.REGISTER) {
            return;
        }
        AuthService.RegisterResult result = plugin.auth().register(
            uuid,
            text(response, "password"),
            text(response, "password2")
        );
        if (result != AuthService.RegisterResult.OK) {
            current.audience.showDialog(plugin.dialogs().register(registerError(result)));
            return;
        }
        current.stage = Stage.LINK;
        String code = plugin.auth().issueCode(uuid);
        current.audience.showDialog(plugin.dialogs().link(code, null));
    }

    private void handleLogin(Pending current, UUID uuid, DialogResponseView response) {
        if (current.stage != Stage.LOGIN) {
            return;
        }
        AuthService.LoginResult result = plugin.auth().login(uuid, text(response, "password"));
        if (result != AuthService.LoginResult.OK) {
            current.audience.showDialog(plugin.dialogs().login(loginError(result)));
            return;
        }
        if (plugin.auth().isLinked(uuid)) {
            finish(current);
            return;
        }
        current.stage = Stage.LINK;
        String code = plugin.auth().issueCode(uuid);
        current.audience.showDialog(plugin.dialogs().link(code, null));
    }

    private void handleRefresh(Pending current, UUID uuid) {
        if (current.stage != Stage.LINK) {
            return;
        }
        String code = plugin.auth().issueCode(uuid);
        current.audience.showDialog(plugin.dialogs().link(code, null));
    }

    private void handleCheck(Pending current, UUID uuid) {
        if (current.stage != Stage.LINK) {
            return;
        }
        if (plugin.auth().isLinked(uuid)) {
            finish(current);
            return;
        }
        String code = plugin.auth().currentCode(uuid);
        if (code == null) {
            code = plugin.auth().issueCode(uuid);
        }
        current.audience.showDialog(plugin.dialogs().link(
            code,
            "Discord ещё не привязан. Введите код в Discord и попробуйте снова."
        ));
    }

    private void finish(Pending current) {
        closeQuietly(current.audience);
        current.future.complete(true);
    }

    private static void closeQuietly(Audience audience) {
        try {
            audience.closeDialog();
        } catch (RuntimeException ignored) {
            // Подключение уже могло закрыться.
        }
    }

    private static String text(DialogResponseView response, String key) {
        if (response == null) {
            return "";
        }
        String value = response.getText(key);
        return value == null ? "" : value;
    }

    private static String registerError(AuthService.RegisterResult result) {
        return switch (result) {
            case ALREADY_REGISTERED -> "Аккаунт уже существует.";
            case TOO_SHORT -> "Пароль должен быть не короче 4 символов.";
            case TOO_LONG -> "Пароль должен быть не длиннее 64 символов.";
            case MISMATCH -> "Пароли не совпадают.";
            case OK -> "";
        };
    }

    private static String loginError(AuthService.LoginResult result) {
        return switch (result) {
            case NO_ACCOUNT -> "Аккаунт не найден. Перезайдите на сервер.";
            case WRONG_PASSWORD -> "Неверный пароль.";
            case OK -> "";
        };
    }
}
