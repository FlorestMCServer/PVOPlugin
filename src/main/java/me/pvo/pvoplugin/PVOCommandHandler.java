package me.pvo.pvoplugin;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class PVOCommandHandler implements CommandExecutor, TabCompleter {
    private final Set<UUID> targetedEntities = new HashSet<>();

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;

        if (args.length > 0 && args[0].equalsIgnoreCase("reload") && player.isOp()) {
            PVOPlugin.getInstance().reloadConfig();
            player.sendMessage("§a[PVO] Конфигурация успешно перезагружена.");
            return true;
        }

        if (args.length == 0 || args[0].equalsIgnoreCase("gui")) {
            PVOGUI.open(player);
            return true;
        }

        // /pvo attack x y z type
        if (args[0].equalsIgnoreCase("attack") && args.length >= 5) {
            try {
                double x = Double.parseDouble(args[1]);
                double y = Double.parseDouble(args[2]);
                double z = Double.parseDouble(args[3]);
                String type = args[4];
                launch(player, x, y, z, type, null);
            } catch (NumberFormatException e) {
                player.sendMessage("§cОшибка: Координаты должны быть числами.");
            }
            return true;
        }

        // /pvo nuke id
        if (args[0].equalsIgnoreCase("nuke") && args.length >= 2) {
            String id = args[1];
            var section = PVOPlugin.getInstance().getConfig().getConfigurationSection("locations." + id);
            if (section != null) {
                double x = section.getDouble("x");
                double y = section.getDouble("y");
                double z = section.getDouble("z");
                launch(player, x, y, z, "nuke", null);
            } else {
                player.sendMessage("§cЦель с ID '" + id + "' не найдена.");
            }
            return true;
        }

        // /pvo player <name>
        if (args[0].equalsIgnoreCase("player") && args.length >= 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                player.sendMessage("§cИгрок '" + args[1] + "' не найден в сети.");
                return true;
            }
            // Локацию игрока берём из его региона — через его планировщик
            target.getScheduler().run(PVOPlugin.getInstance(), (task) -> {
                Location tl = target.getLocation().clone();
                launch(player, tl.getX(), tl.getY(), tl.getZ(), "fast", target);
            }, null);
            return true;
        }

        // /pvo tnt
        if (args[0].equalsIgnoreCase("tnt")) {
            double price = PVOPlugin.getInstance().getConfig().getDouble("economy.prices.tnt-defense", 50000.0);
            if (EconomyManager.withdraw(player, price)) {
                activatePVOMode(player);
                player.sendMessage("§a[PVO] Режим защиты активирован на 60 сек.");
            } else {
                player.sendMessage("§cНедостаточно денег для активации ПВО!");
            }
            return true;
        }

        return true;
    }

    /**
     * Безопасный запуск ракеты на Folia.
     * Никогда не трогаем Location.getChunk() синхронно — только getChunkAtAsync.
     */
    private void launch(Player p, double x, double y, double z, String type, Entity target) {
        String configWorld = PVOPlugin.getInstance().getConfig().getString("settings.target-world", "countries");
        World targetWorld = Bukkit.getWorld(configWorld);
        if (targetWorld == null) targetWorld = p.getWorld();
        if (target != null) targetWorld = target.getWorld();

        final World world = targetWorld;
        final Location targetLoc = (target != null)
                ? target.getLocation().clone()
                : new Location(world, x, y, z);

        final int chunkX = targetLoc.getBlockX() >> 4;
        final int chunkZ = targetLoc.getBlockZ() >> 4;

        final String finalType = type;
        final Entity finalTarget = target;

        // Асинхронно грузим чанк цели (работает и для незагруженных чанков)
        world.getChunkAtAsync(chunkX, chunkZ, true).thenAccept(chunk -> {
            // Колбэк может быть в любом потоке — планируем в регионе цели
            Bukkit.getRegionScheduler().execute(PVOPlugin.getInstance(), targetLoc, () -> {
                try {
                    // Тикет на чанк цели — снимется в MissileTask после взрыва
                    chunk.addPluginChunkTicket(PVOPlugin.getInstance());
                } catch (Throwable ignored) {}

                // Вычисляем стартовую точку в мире цели
                double angle = ThreadLocalRandom.current().nextDouble(0, Math.PI * 2);
                double offsetX = Math.cos(angle) * 80.0;
                double offsetZ = Math.sin(angle) * 80.0;

                Location start = new Location(
                        world,
                        targetLoc.getX() + offsetX,
                        Math.max(targetLoc.getY() + 40.0, world.getMinHeight() + 5),
                        targetLoc.getZ() + offsetZ
                );

                // Запускаем ракету. MissileTask сам асинхронно подгрузит чанк старта.
                new MissileTask(start, targetLoc, finalType, finalTarget);

                if (!finalType.equals("pvo_internal")) {
                    p.sendMessage("§e[PVO] Ракета (" + finalType + ") успешно запущена!");
                }
            });
        }).exceptionally(ex -> {
            PVOPlugin.getInstance().getLogger().warning("[PVO] Не удалось загрузить чанк цели: " + ex.getMessage());
            p.sendMessage("§c[PVO] Ошибка загрузки чанка цели.");
            return null;
        });
    }

    private void activatePVOMode(Player player) {
        final int[] ticks = {0};

        player.getScheduler().runAtFixedRate(PVOPlugin.getInstance(), (task) -> {
            if (!player.isOnline()) {
                task.cancel();
                return;
            }

            ticks[0] += 20;
            if (ticks[0] >= 60 * 20) {
                task.cancel();
                player.sendMessage("§7[PVO] Режим защиты деактивирован.");
                return;
            }

            List<Entity> nearby = player.getNearbyEntities(100, 100, 100);
            for (Entity e : nearby) {
                if (e instanceof TNTPrimed tnt) {
                    UUID id = tnt.getUniqueId();
                    if (targetedEntities.add(id)) {
                        Location tl = tnt.getLocation().clone();
                        // launch ожидает Player-отправителя и координаты
                        launch(player, tl.getX(), tl.getY(), tl.getZ(), "pvo_internal", tnt);
                    }
                }
            }
        }, null, 1L, 20L);
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String a, String[] args) {
        if (args.length == 1) return Arrays.asList("gui", "tnt", "nuke", "attack", "player", "reload");
        if (args.length == 2 && args[0].equalsIgnoreCase("nuke")) {
            var section = PVOPlugin.getInstance().getConfig().getConfigurationSection("locations");
            if (section != null) return new ArrayList<>(section.getKeys(false));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("player")) {
            List<String> names = new ArrayList<>();
            for (Player pl : Bukkit.getOnlinePlayers()) names.add(pl.getName());
            return names;
        }
        if (args.length == 5 && args[0].equalsIgnoreCase("attack")) {
            return Arrays.asList("fast", "heavy", "nuke");
        }
        return Collections.emptyList();
    }
}