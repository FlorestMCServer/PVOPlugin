package me.pvo.pvoplugin;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

public class GUIListener implements Listener {

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        String title = e.getView().getTitle();

        // Быстрая проверка заголовка
        if (title.contains("PVO") || title.contains("страну") || title.contains("Подтверждение") || title.contains("цель")) {
            e.setCancelled(true);

            if (!(e.getWhoClicked() instanceof Player)) return;
            Player p = (Player) e.getWhoClicked();
            ItemStack item = e.getCurrentItem();

            if (item == null || item.getType() == Material.AIR) return;

            // Логика меню управления
            if (title.equals("§0Пульт управления PVO")) {
                if (item.getType() == Material.IRON_BLOCK) {
                    p.performCommand("pvo tnt");
                    safeCloseInventory(p);
                } else if (item.getType() == Material.TNT) {
                    safeCloseInventory(p);
                    p.sendMessage("§e[PVO] Используйте: §f/pvo attack x y z type");
                    p.sendMessage("§7Стоимость: §a1,000,000");
                } else if (item.getType() == Material.NETHERITE_BLOCK) {
                    PVOGUI.openNukeSelection(p);
                } else if (item.getType() == Material.PLAYER_HEAD) {
                    PVOGUI.openPlayerList(p);
                }
            }

            // Логика выбора страны
            else if (title.equals("§4Выберите страну")) {
                if (item.hasItemMeta() && item.getItemMeta().hasLore()) {
                    String id = item.getItemMeta().getLore().get(0);
                    PVOGUI.openConfirm(p, id);
                }
            }

            // Логика выбора цели (игрока)
            else if (title.equals("§0Выберите цель")) {
                String targetName = ChatColor.stripColor(item.getItemMeta().getDisplayName());
                double price = PVOPlugin.getInstance().getConfig().getDouble("economy.prices.player-kill", 100000.0);

                if (EconomyManager.withdraw(p, price)) {
                    p.performCommand("pvo player " + targetName);
                    safeCloseInventory(p);
                } else {
                    p.sendMessage("§c[PVO] Недостаточно средств! Нужно: §e" + String.format("%.0f", price));
                }
            }

            // Логика подтверждения ядерного удара
            else if (title.startsWith("§0Подтверждение")) {
                if (item.getType() == Material.LIME_WOOL) {
                    String id = title.split(": ")[1];
                    double price = PVOPlugin.getInstance().getConfig().getDouble("economy.prices.nuke-strike", 2.0E12);

                    if (EconomyManager.withdraw(p, price)) {
                        p.performCommand("pvo nuke " + id);
                        p.sendMessage("§a[PVO] Оплата принята. Ракета запущена!");
                    } else {
                        p.sendMessage("§c[PVO] Ошибка! У вас нет §e" + String.format("%.0f", price) + " §cдля ядерного удара!");
                    }
                    safeCloseInventory(p);
                } else if (item.getType() == Material.RED_WOOL) {
                    safeCloseInventory(p);
                    p.sendMessage("§f[PVO] Операция отменена.");
                }
            }
        }
    }

    /**
     * Безопасное закрытие инвентаря на Folia.
     * Выполняется в следующем тике в потоке игрока.
     */
    private void safeCloseInventory(Player p) {
        p.getScheduler().run(PVOPlugin.getInstance(), (task) -> {
            p.closeInventory();
        }, null);
    }
}