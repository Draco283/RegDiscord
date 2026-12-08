package ru.example.regdiscord;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.ArrayList;
import java.util.List;

public final class Dialogs {

    public static final Key REGISTER = Key.key("regdiscord:register");
    public static final Key LOGIN = Key.key("regdiscord:login");
    public static final Key LINK_REFRESH = Key.key("regdiscord:link_refresh");
    public static final Key LINK_CHECK = Key.key("regdiscord:link_check");

    private static final int BODY_WIDTH = 320;
    private static final int INPUT_WIDTH = 300;
    private static final int BUTTON_WIDTH = 200;
    private static final int SMALL_BUTTON_WIDTH = 150;

    private final Main plugin;

    public Dialogs(Main plugin) {
        this.plugin = plugin;
    }

    public Dialog register(String error) {
        List<DialogBody> body = new ArrayList<>();
        addError(body, error);
        body.add(DialogBody.plainMessage(
            Component.text("Придумайте пароль для входа на сервер. ", NamedTextColor.GRAY)
                .append(Component.text("Пароль должен быть не короче 4 символов.", NamedTextColor.WHITE)),
            BODY_WIDTH
        ));

        return Dialog.create(builder -> builder.empty()
            .base(DialogBase.builder(Component.text("Регистрация"))
                .canCloseWithEscape(false)
                .body(body)
                .inputs(List.of(
                    DialogInput.text("password", Component.text("Пароль"))
                        .width(INPUT_WIDTH)
                        .maxLength(64)
                        .build(),
                    DialogInput.text("password2", Component.text("Повторите пароль"))
                        .width(INPUT_WIDTH)
                        .maxLength(64)
                        .build()
                ))
                .build())
            .type(DialogType.notice(ActionButton.create(
                Component.text("Создать аккаунт"),
                Component.text("Сохранить пароль и перейти к привязке Discord"),
                BUTTON_WIDTH,
                DialogAction.customClick(REGISTER, null)
            ))));
    }

    public Dialog login(String error) {
        List<DialogBody> body = new ArrayList<>();
        addError(body, error);
        body.add(DialogBody.plainMessage(
            Component.text("Введите пароль, чтобы войти на сервер.", NamedTextColor.GRAY),
            BODY_WIDTH
        ));

        return Dialog.create(builder -> builder.empty()
            .base(DialogBase.builder(Component.text("Вход"))
                .canCloseWithEscape(false)
                .body(body)
                .inputs(List.of(
                    DialogInput.text("password", Component.text("Пароль"))
                        .width(INPUT_WIDTH)
                        .maxLength(64)
                        .build()
                ))
                .build())
            .type(DialogType.notice(ActionButton.create(
                Component.text("Войти"),
                Component.text("Проверить пароль"),
                BUTTON_WIDTH,
                DialogAction.customClick(LOGIN, null)
            ))));
    }

    public Dialog link(String code, String error) {
        List<DialogBody> body = new ArrayList<>();
        addError(body, error);
        body.add(DialogBody.plainMessage(linkMessage(code), BODY_WIDTH));

        ActionButton refresh = ActionButton.create(
            Component.text("Обновить код"),
            Component.text("Создать новый код и аннулировать старый"),
            SMALL_BUTTON_WIDTH,
            DialogAction.customClick(LINK_REFRESH, null)
        );
        ActionButton check = ActionButton.create(
            Component.text("Я привязал"),
            Component.text("Проверить привязку вручную"),
            SMALL_BUTTON_WIDTH,
            DialogAction.customClick(LINK_CHECK, null)
        );

        return Dialog.create(builder -> builder.empty()
            .base(DialogBase.builder(Component.text("Привязка Discord"))
                .canCloseWithEscape(false)
                .body(body)
                .build())
            .type(DialogType.multiAction(List.of(refresh, check), null, 2)));
    }

    private Component linkMessage(String code) {
        String safeCode = code == null || code.isBlank() ? "------" : code;

        Component message = Component.text("1. Откройте Discord и нажмите кнопку «Подать заявку».", NamedTextColor.GRAY)
            .append(Component.newline())
            .append(Component.text("2. Введите код: ", NamedTextColor.GRAY))
            .append(Component.text(safeCode, NamedTextColor.AQUA, TextDecoration.BOLD)
                .clickEvent(ClickEvent.copyToClipboard(safeCode))
                .hoverEvent(HoverEvent.showText(Component.text("Нажмите, чтобы скопировать"))))
            .append(Component.newline())
            .append(Component.text("3. Вернитесь в игру. Вход завершится автоматически после привязки.", NamedTextColor.GRAY));

        long ttl = plugin.auth().codeTtlSeconds();
        String ttlText = ttl >= 60 ? (ttl / 60) + " мин." : ttl + " сек.";
        message = message.append(Component.newline())
            .append(Component.text("Код действует " + ttlText + ".", NamedTextColor.DARK_GRAY));

        String invite = plugin.getConfig().getString("discord.invite", "");
        if (invite != null && !invite.isBlank()) {
            // Не используем openUrl: в configuration-фазе это может оставить игрока
            // на замороженном экране (Paper issue #13708). Копирование безопаснее.
            Component inviteComponent = Component.text(invite, NamedTextColor.AQUA)
                .clickEvent(ClickEvent.copyToClipboard(invite))
                .hoverEvent(HoverEvent.showText(Component.text("Нажмите, чтобы скопировать")));
            message = message.append(Component.newline())
                .append(Component.text("Discord: ", NamedTextColor.GRAY))
                .append(inviteComponent);
        }
        return message;
    }

    private static void addError(List<DialogBody> body, String error) {
        if (error != null && !error.isBlank()) {
            body.add(DialogBody.plainMessage(Component.text(error, NamedTextColor.RED), BODY_WIDTH));
        }
    }
}
