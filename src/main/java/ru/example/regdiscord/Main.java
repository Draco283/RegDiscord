package ru.example.regdiscord;

import org.bukkit.plugin.java.JavaPlugin;

public final class Main extends JavaPlugin {

    private PlayerStore store;
    private AuthService auth;
    private Dialogs dialogs;
    private JoinGate joinGate;
    private LinkApiServer api;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        store = new PlayerStore(this);
        auth = new AuthService(store, getConfig().getLong("auth.code-ttl-seconds", 300L));
        dialogs = new Dialogs(this);
        joinGate = new JoinGate(this);
        getServer().getPluginManager().registerEvents(joinGate, this);

        api = new LinkApiServer(this);
        api.start();

        getServer().getScheduler().runTaskTimer(this, auth::cleanupExpired, 20L * 60L, 20L * 60L);
        getLogger().info("RegDiscord включён. Вход работает через окно Paper Dialog API и HTTP API для Discord-бота.");
    }

    @Override
    public void onDisable() {
        if (api != null) {
            api.stop();
        }
        if (joinGate != null) {
            joinGate.shutdown();
        }
        if (store != null) {
            store.save();
        }
    }

    public AuthService auth() {
        return auth;
    }

    public Dialogs dialogs() {
        return dialogs;
    }

    public JoinGate joinGate() {
        return joinGate;
    }
}
