package me.pvo.pvoplugin;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

public class PVOGUI {
    public static void open(Player p) {
        Inventory inv = Bukkit.createInventory((InventoryHolder) null, 27, "§0Пульт управления PVO");
        ItemStack frame = create(Material.GRAY_STAINED_GLASS_PANE, " ");

        for (int i = 0; i < 27; ++i) {
            inv.setItem(i, frame);
        }

        FileConfiguration config = PVOPlugin.getInstance().getConfig();
        String tntPrice = formatPrice(config.getDouble("economy.prices.tnt-defense"));
        String nukePrice = formatPrice(config.getDouble("economy.prices.nuke-strike"));
        String killPrice = formatPrice(config.getDouble("economy.prices.player-kill"));
        inv.setItem(10, create(Material.IRON_BLOCK, "§b§lПВО ЗАЩИТА", "§7Перехват ТНТ в радиусе", "§7Стоимость: §a" + tntPrice));
        inv.setItem(12, create(Material.TNT, "§c§lРУЧНОЙ УДАР", "§7Одиночная ракета по координатам", "§7Инфо в чате: §f/pvo attack"));
        inv.setItem(14, create(Material.NETHERITE_BLOCK, "§4§lЯДЕРНЫЙ УДАР", "§7Массовое поражение городов", "§7Стоимость: §a" + nukePrice));
        inv.setItem(16, create(Material.PLAYER_HEAD, "§e§lЛИКВИДАЦИЯ", "§7Точечный удар по игроку", "§7Стоимость: §a" + killPrice));
        p.openInventory(inv);
    }

    public static void openPlayerList(Player p) {
        Inventory inv = Bukkit.createInventory((InventoryHolder) null, 54, "§0Выберите цель");

        for (Player target : Bukkit.getOnlinePlayers()) {
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) head.getItemMeta();
            if (meta != null) {
                meta.setOwningPlayer(target);
                meta.setDisplayName("§e" + target.getName());
                List<String> lore = new ArrayList();
                lore.add("§7Нажмите, чтобы запустить");
                lore.add("§7ракету по этому игроку.");
                meta.setLore(lore);
                head.setItemMeta(meta);
            }

            inv.addItem(new ItemStack[]{head});
        }

        p.openInventory(inv);
    }

    public static void openNukeSelection(Player p) {
        Inventory inv = Bukkit.createInventory((InventoryHolder) null, 27, "§4Выберите страну");
        ConfigurationSection section = PVOPlugin.getInstance().getConfig().getConfigurationSection("locations");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                inv.addItem(new ItemStack[]{create(Material.RED_WOOL, "§f" + section.getString(key + ".name"), key, "§7Нажмите для перехода", "§7к подтверждению.")});
            }
        }

        p.openInventory(inv);
    }

    public static void openConfirm(Player p, String id) {
        Inventory inv = Bukkit.createInventory((InventoryHolder) null, 27, "§0Подтверждение: " + id);
        double price = PVOPlugin.getInstance().getConfig().getDouble("economy.prices.nuke-strike");
        inv.setItem(11, create(Material.LIME_WOOL, "§a§lПОДТВЕРДИТЬ", "§7С вашего баланса будет", "§7списано: §e" + formatPrice(price)));
        inv.setItem(15, create(Material.RED_WOOL, "§c§lОТМЕНИТЬ", "§7Вернуться назад"));
        p.openInventory(inv);
    }

    private static ItemStack create(Material m, String n, String... lore) {
        ItemStack s = new ItemStack(m);
        ItemMeta mt = s.getItemMeta();
        if (mt != null) {
            mt.setDisplayName(n);
            List<String> l = new ArrayList();

            for (String line : lore) {
                l.add(line);
            }

            mt.setLore(l);
            s.setItemMeta(mt);
        }

        return s;
    }

    private static String formatPrice(double price) {
        if (price >= 1.0E12) {
            return String.format("%.1f трлн.", price / 1.0E12);
        } else {
            return price >= (double) 1000000.0F ? String.format("%.1f млн.", price / (double) 1000000.0F) : String.format("%.0f", price);
        }
    }
}