package de.farmwelt;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public class Farmwelt extends JavaPlugin implements Listener, TabExecutor {

    private static final String GUI_TITLE = "§2§lFarmwelt §8» §7Auswahl";
    private static final int SLOT_FARM = 11;
    private static final int SLOT_MAIN = 15;
    private static final int SLOT_CLOSE = 22;

    /** Markiert unser Menü, damit wir Klicks darin abbrechen können. */
    private static class GuiHolder implements InventoryHolder {
        private Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private String farmName;
    private boolean createIfMissing;
    private World.Environment environment;
    private String mainWorldName;

    // ------------------------------------------------------------------
    // Start
    // ------------------------------------------------------------------

    @Override
    public void onEnable() {
        saveDefaultConfig();

        farmName = getConfig().getString("farm-world.name", "farmwelt");
        createIfMissing = getConfig().getBoolean("farm-world.create-if-missing", true);
        mainWorldName = getConfig().getString("main-world", "");
        try {
            environment = World.Environment.valueOf(
                    getConfig().getString("farm-world.environment", "NORMAL").toUpperCase());
        } catch (IllegalArgumentException ex) {
            environment = World.Environment.NORMAL;
        }

        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("farmwelt")).setExecutor(this);

        // Farmwelt nach dem Start laden bzw. erstellen
        Bukkit.getScheduler().runTask(this, () -> {
            World w = getFarmWorld();
            if (w == null) {
                getLogger().warning("Die Farmwelt '" + farmName + "' existiert nicht und wurde nicht erstellt.");
            } else {
                getLogger().info("Farmwelt '" + farmName + "' ist bereit.");
            }
        });
    }

    // ------------------------------------------------------------------
    // Welten
    // ------------------------------------------------------------------

    /** Lädt die Farmwelt oder erstellt sie, falls sie fehlt (und es erlaubt ist). */
    private World getFarmWorld() {
        World w = Bukkit.getWorld(farmName);
        if (w != null) return w;

        boolean folderExists = new java.io.File(Bukkit.getWorldContainer(), farmName).exists();
        if (!folderExists && !createIfMissing) return null;

        return new WorldCreator(farmName).environment(environment).createWorld();
    }

    private World getMainWorld() {
        if (mainWorldName != null && !mainWorldName.isEmpty()) {
            World w = Bukkit.getWorld(mainWorldName);
            if (w != null) return w;
        }
        return Bukkit.getWorlds().get(0);
    }

    private Location farmSpawn(World w) {
        if (getConfig().isSet("farm-world.spawn.x")) {
            return new Location(w,
                    getConfig().getDouble("farm-world.spawn.x"),
                    getConfig().getDouble("farm-world.spawn.y"),
                    getConfig().getDouble("farm-world.spawn.z"),
                    (float) getConfig().getDouble("farm-world.spawn.yaw"),
                    (float) getConfig().getDouble("farm-world.spawn.pitch"));
        }
        Location s = w.getSpawnLocation().add(0.5, 0, 0.5);
        if (w.getEnvironment() == World.Environment.NORMAL) {
            s.setY(w.getHighestBlockYAt(s) + 1);
        }
        return s;
    }

    // ------------------------------------------------------------------
    // Menü
    // ------------------------------------------------------------------

    private ItemStack item(Material mat, String name, String... lore) {
        ItemStack it = new ItemStack(mat);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(Arrays.asList(lore));
        it.setItemMeta(meta);
        return it;
    }

    private void openGui(Player player) {
        GuiHolder holder = new GuiHolder();
        Inventory inv = Bukkit.createInventory(holder, 27, GUI_TITLE);
        holder.inv = inv;

        ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, filler);

        World farm = Bukkit.getWorld(farmName);
        int online = farm == null ? 0 : farm.getPlayers().size();
        boolean inFarm = player.getWorld().getName().equals(farmName);
        boolean inMain = player.getWorld().equals(getMainWorld());

        inv.setItem(SLOT_FARM, item(Material.GRASS_BLOCK, "§a§lFarmwelt betreten",
                "§7Reise in die Farmwelt,",
                "§7um Ressourcen zu sammeln.",
                " ",
                "§7Spieler dort: §f" + online,
                " ",
                inFarm ? "§cDu bist bereits hier." : "§eKlicke zum Teleportieren"));

        inv.setItem(SLOT_MAIN, item(Material.RED_BED, "§e§lZurück zur Hauptwelt",
                "§7Kehre zum Spawn der",
                "§7Hauptwelt zurück.",
                " ",
                inMain ? "§cDu bist bereits hier." : "§eKlicke zum Teleportieren"));

        inv.setItem(SLOT_CLOSE, item(Material.BARRIER, "§cSchließen"));

        player.openInventory(inv);
        player.playSound(player.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.6f, 1.2f);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof GuiHolder)) return;
        event.setCancelled(true);

        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getClickedInventory() != event.getInventory()) return;

        int slot = event.getRawSlot();
        if (slot == SLOT_FARM) {
            Bukkit.getScheduler().runTask(this, () -> {
                player.closeInventory();
                goToFarm(player);
            });
        } else if (slot == SLOT_MAIN) {
            Bukkit.getScheduler().runTask(this, () -> {
                player.closeInventory();
                goToMain(player);
            });
        } else if (slot == SLOT_CLOSE) {
            Bukkit.getScheduler().runTask(this, player::closeInventory);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof GuiHolder) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------
    // Teleport
    // ------------------------------------------------------------------

    private void goToFarm(Player player) {
        World w = getFarmWorld();
        if (w == null) {
            player.sendMessage("§cDie Farmwelt konnte nicht geladen werden. Sag einem Admin Bescheid!");
            return;
        }
        if (player.getWorld().equals(w)) {
            player.sendMessage("§eDu bist bereits in der Farmwelt.");
            return;
        }
        teleport(player, farmSpawn(w), "§aDu wurdest in die §2Farmwelt §ateleportiert. Viel Erfolg beim Farmen!");
    }

    private void goToMain(Player player) {
        World w = getMainWorld();
        if (player.getWorld().equals(w)) {
            player.sendMessage("§eDu bist bereits in der Hauptwelt.");
            return;
        }
        teleport(player, w.getSpawnLocation().add(0.5, 0, 0.5), "§aDu wurdest zur §eHauptwelt §ateleportiert.");
    }

    private void teleport(Player player, Location loc, String message) {
        player.teleport(loc);
        player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
        player.sendMessage(message);
    }

    // ------------------------------------------------------------------
    // Befehl: /farmwelt   und   /farmwelt setspawn
    // ------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Nur Spieler können das Menü öffnen.");
            return true;
        }

        if (args.length >= 1 && args[0].equalsIgnoreCase("setspawn")) {
            if (!player.hasPermission("farmwelt.admin")) {
                player.sendMessage("§cDazu hast du keine Berechtigung.");
                return true;
            }
            if (!player.getWorld().getName().equals(farmName)) {
                player.sendMessage("§cDu musst dafür in der Farmwelt stehen.");
                return true;
            }
            Location l = player.getLocation();
            getConfig().set("farm-world.spawn.x", l.getX());
            getConfig().set("farm-world.spawn.y", l.getY());
            getConfig().set("farm-world.spawn.z", l.getZ());
            getConfig().set("farm-world.spawn.yaw", (double) l.getYaw());
            getConfig().set("farm-world.spawn.pitch", (double) l.getPitch());
            saveConfig();
            player.sendMessage("§aFarmwelt-Spawn wurde auf deine Position gesetzt.");
            return true;
        }

        if (!player.hasPermission("farmwelt.use")) {
            player.sendMessage("§cDazu hast du keine Berechtigung.");
            return true;
        }
        openGui(player);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1 && sender.hasPermission("farmwelt.admin")
                && "setspawn".startsWith(args[0].toLowerCase())) {
            return List.of("setspawn");
        }
        return Collections.emptyList();
    }
}
