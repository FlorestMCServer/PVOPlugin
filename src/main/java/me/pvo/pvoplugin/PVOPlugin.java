package me.pvo.pvoplugin;

import org.bukkit.plugin.java.JavaPlugin;
import java.util.logging.Logger;

public class PVOPlugin extends JavaPlugin {
    private static PVOPlugin instance;
    private boolean economyEnabled = false;

    @Override
    public void onEnable() {
        instance = this;
        this.saveDefaultConfig();

        // Проверяем экономику один раз и сохраняем статус
        this.economyEnabled = EconomyManager.setupEconomy();

        if (!this.economyEnabled) {
            this.getLogger().severe(String.format("[%s] - Vault не найден или нет плагина экономики! Функции будут бесплатными.", this.getDescription().getName()));
        } else {
            this.getLogger().info(String.format("[%s] - Система экономики успешно подключена через Vault.", this.getDescription().getName()));
        }

        // Регистрация команд
        PVOCommandHandler handler = new PVOCommandHandler();
        if (this.getCommand("pvo") != null) {
            this.getCommand("pvo").setExecutor(handler);
            this.getCommand("pvo").setTabCompleter(handler);
        }

        // Регистрация событий
        this.getServer().getPluginManager().registerEvents(new GUIListener(), this);

        this.showStartupMessage();
    }

    @Override
    public void onDisable() {
        this.getLogger().info("PVOPlugin v1.5.5 успешно выключен.");
    }

    private void showStartupMessage() {
        Logger logger = this.getLogger();
        String worldName = this.getConfig().getString("settings.target-world", "countries");

        logger.info("========================================");
        logger.info("PVOPlugin v1.5.5 — АКТИВИРОВАН (FOLIA READY)");
        logger.info("Мир системы: " + worldName);
        logger.info("Статус экономики: " + (this.economyEnabled ? "РАБОТАЕТ" : "ВЫКЛЮЧЕНА (Бесплатно)"));
        logger.info("Разработчик: FlorestOne4185, FlorestMC");
        logger.info("========================================");
    }

    public static PVOPlugin getInstance() {
        return instance;
    }

    public boolean isEconomyEnabled() {
        return economyEnabled;
    }
}