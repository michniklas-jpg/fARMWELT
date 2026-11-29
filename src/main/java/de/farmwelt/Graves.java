package de.farmwelt;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Skull;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Gräber: Wer in der Hauptwelt oder PvP-Welt stirbt, bekommt an der Todesstelle einen Kopf mit Namen darüber.
 * Der Loot liegt im Grab. In der Hauptwelt dürfen nur der Besitzer und Operatoren es öffnen,
 * in der PvP-Welt jeder.
 */
final class Graves implements Listener {

    record Pos(String world, int x, int y, int z) {
    }

    static final class Grave {
        final UUID id;
        final UUID owner;
        final String ownerName;
        final Pos pos;
        final boolean open;
        final long created;
        final List<ItemStack> items = new ArrayList<>();
        int xp;
        UUID holo;

        Grave(UUID id, UUID owner, String ownerName, Pos pos, boolean open, long created) {
            this.id = id;
            this.owner = owner;
            this.ownerName = ownerName;
            this.pos = pos;
            this.open = open;
            this.created = created;
        }
    }

    static final class Holder implements InventoryHolder {
        final UUID graveId;
        Inventory inv;

        Holder(UUID graveId) {
            this.graveId = graveId;
        }

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final Farmwelt plugin;
    private final File file;
    private final Object fileLock = new Object();
    private final Map<Pos, Grave> byPos = new HashMap<>();
    private final Map<UUID, Grave> byId = new HashMap<>();
    private final Map<UUID, Inventory> openInv = new HashMap<>();

    Graves(Farmwelt plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "graves.yml");
    }

    // ------------------------------------------------------------------
    // Start / Stop
    // ------------------------------------------------------------------

    void enable() {
        load();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        for (Grave g : new ArrayList<>(byId.values())) spawnHolo(g);
        // Ablauf offener PvP-Gräber
        Bukkit.getScheduler().runTaskTimer(plugin, this::expire, 600L, 600L);
    }

    void disable() {
        for (Inventory inv : new ArrayList<>(openInv.values())) {
            for (HumanEntity v : new ArrayList<>(inv.getViewers())) v.closeInventory();
        }
        for (Grave g : byId.values()) removeHolo(g);
        save(true);
    }

    private boolean enabled() {
        return plugin.getConfig().getBoolean("graves.enabled", true);
    }

    private void expire() {
        long minutes = plugin.getConfig().getLong("graves.pvp-expire-minutes", 10);
        if (minutes <= 0 || byId.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Grave g : new ArrayList<>(byId.values())) {
            if (g.open && now - g.created >= minutes * 60_000L && !openInv.containsKey(g.id)) remove(g, true);
        }
    }

    // ------------------------------------------------------------------
    // Hilfen
    // ------------------------------------------------------------------

    private static Pos pos(Block b) {
        return new Pos(b.getWorld().getName(), b.getX(), b.getY(), b.getZ());
    }

    private boolean isAdmin(Player p) {
        if (!plugin.getConfig().getBoolean("graves.admin-bypass", true)) return false;
        return p.isOp() || p.hasPermission("farmwelt.grave.admin");
    }

    private boolean canLoot(Player p, Grave g) {
        return g.open || g.owner.equals(p.getUniqueId()) || isAdmin(p);
    }

    private boolean usable(Block b) {
        Material t = b.getType();
        if (byPos.containsKey(pos(b))) return false;
        if (t.isAir() || t == Material.WATER || t == Material.SNOW) return true;
        String n = t.name();
        return n.endsWith("GRASS") || n.equals("FERN") || n.equals("TALL_GRASS");
    }

    private Block findSpot(Location l) {
        World w = l.getWorld();
        int minY = w.getMinHeight();
        int maxY = w.getMaxHeight() - 1;
        int y = Math.max(minY + 1, Math.min(maxY - 1, l.getBlockY()));
        for (int dy = 0; dy <= 6; dy++) {
            int[] signs = dy == 0 ? new int[]{1} : new int[]{1, -1};
            for (int sign : signs) {
                int yy = y + dy * sign;
                if (yy <= minY || yy >= maxY) continue;
                Block b = w.getBlockAt(l.getBlockX(), yy, l.getBlockZ());
                if (usable(b)) return b;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Tod -> Grab
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent e) {
        if (!enabled()) return;
        Player p = e.getEntity();
        World w = p.getWorld();
        boolean pvp = plugin.isPvpWorld(w);
        if (!pvp && !w.equals(plugin.getMainWorld())) return;

        // Bei "Inventar behalten" (Gamerule) wird trotzdem ein Grab erstellt, außer es ist ausgeschaltet
        boolean keep = e.getKeepInventory();
        if (keep && !plugin.getConfig().getBoolean("graves.override-keep-inventory", true)) return;

        List<ItemStack> drops = new ArrayList<>();
        if (keep) {
            for (ItemStack it : p.getInventory().getContents()) {
                if (it != null && !it.getType().isAir()) drops.add(it.clone());
            }
        } else {
            for (ItemStack it : e.getDrops()) {
                if (it != null && !it.getType().isAir()) drops.add(it.clone());
            }
        }
        int xp = e.getKeepLevel() ? Math.min(100, p.getLevel() * 7) : e.getDroppedExp();
        if (drops.isEmpty() && xp <= 0) return;

        try {
            Block spot = findSpot(p.getLocation());
            if (spot == null) return; // kein Platz: normale Drops, damit nichts verloren geht

            // Limit pro Spieler: das älteste Grab löst sich auf und lässt seinen Loot fallen
            int max = Math.max(1, plugin.getConfig().getInt("graves.max-per-player", 5));
            List<Grave> mine = new ArrayList<>();
            for (Grave og : byId.values()) if (og.owner.equals(p.getUniqueId())) mine.add(og);
            mine.sort((x, y) -> Long.compare(x.created, y.created));
            while (mine.size() >= max) remove(mine.remove(0), true);

            boolean open = pvp && plugin.getConfig().getBoolean("graves.pvp-world-open", true);
            Grave g = new Grave(UUID.randomUUID(), p.getUniqueId(), p.getName(), pos(spot), open, System.currentTimeMillis());
            g.items.addAll(drops);
            g.xp = xp;

            spot.setType(Material.PLAYER_HEAD, false);
            byPos.put(g.pos, g);
            byId.put(g.id, g);
            try {
                if (spot.getState() instanceof Skull sk) {
                    sk.setOwningPlayer(Bukkit.getOfflinePlayer(p.getUniqueId()));
                    sk.update(true, false);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Kopf-Besitzer konnte nicht gesetzt werden: " + ex);
            }
            try {
                spawnHolo(g);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Namens-Hologramm konnte nicht erstellt werden: " + ex);
            }

            // Erst jetzt (alles hat geklappt) die normalen Drops entfernen
            if (keep) {
                e.setKeepInventory(false);
                e.setKeepLevel(false);
                e.setNewLevel(0);
                e.setNewExp(0);
                e.setNewTotalExp(0);
                p.getInventory().clear();
            }
            e.getDrops().clear();
            e.setDroppedExp(0);
            save(false);

            plugin.getLogger().info("Grab f\u00fcr " + p.getName() + " bei " + w.getName() + " "
                    + spot.getX() + " " + spot.getY() + " " + spot.getZ() + " (" + g.items.size() + " Stacks)");
            p.sendMessage("\u00a77\u2620 Dein Grab: \u00a7f" + spot.getX() + " " + spot.getY() + " " + spot.getZ()
                    + " \u00a78(" + w.getName() + ")" + (open ? " \u00a7c- in der PvP-Welt kann es jeder looten!"
                    : " \u00a77- nur du kannst es \u00f6ffnen. \u00a78(/grab)"));
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("Grab konnte nicht erstellt werden, normale Drops bleiben: " + ex);
        }
    }

    // ------------------------------------------------------------------
    // Hologramm (Name über dem Kopf)
    // ------------------------------------------------------------------

    private void spawnHolo(Grave g) {
        World w = Bukkit.getWorld(g.pos.world());
        if (w == null || !w.isChunkLoaded(g.pos.x() >> 4, g.pos.z() >> 4)) return;
        removeHolo(g);
        Location l = new Location(w, g.pos.x() + 0.5, g.pos.y() + 0.85, g.pos.z() + 0.5);
        final String text = "§c☠ §f§l" + g.ownerName + "\n§7" + (g.open ? "Grab · jeder darf looten" : "Grab");
        TextDisplay td = w.spawn(l, TextDisplay.class, e -> {
            e.setText(text);
            e.setBillboard(Display.Billboard.CENTER);
            e.setPersistent(false); // wird bei Chunk-Laden neu erzeugt, bleibt nie als Waise zurück
        });
        g.holo = td.getUniqueId();
    }

    private void removeHolo(Grave g) {
        if (g.holo == null) return;
        Entity e = Bukkit.getEntity(g.holo);
        if (e != null) e.remove();
        g.holo = null;
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (byId.isEmpty()) return;
        String world = event.getWorld().getName();
        int cx = event.getChunk().getX();
        int cz = event.getChunk().getZ();
        for (Grave g : byId.values()) {
            if (g.pos.world().equals(world) && (g.pos.x() >> 4) == cx && (g.pos.z() >> 4) == cz) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (byId.containsKey(g.id)) spawnHolo(g);
                });
            }
        }
    }

    // ------------------------------------------------------------------
    // Öffnen
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        Block b = e.getClickedBlock();
        if (b == null || b.getType() != Material.PLAYER_HEAD || byPos.isEmpty()) return;
        Grave g = byPos.get(pos(b));
        if (g == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (!canLoot(p, g)) {
            p.sendMessage("§cDas ist das Grab von §f" + g.ownerName + "§c. Du kannst es nicht öffnen.");
            return;
        }
        if (p.isSneaking() && !openInv.containsKey(g.id)) quickLoot(p, g);
        else open(p, g);
    }

    private void open(Player p, Grave g) {
        Inventory inv = openInv.get(g.id);
        if (inv == null) {
            Holder h = new Holder(g.id);
            inv = Bukkit.createInventory(h, 54, "§8Grab von " + g.ownerName);
            h.inv = inv;
            for (ItemStack it : g.items) {
                for (ItemStack left : inv.addItem(it.clone()).values()) {
                    p.getWorld().dropItemNaturally(p.getLocation(), left);
                }
            }
            openInv.put(g.id, inv);
        }
        p.openInventory(inv);
        p.playSound(p.getLocation(), "block.chest.open", 0.6f, 1.0f);
    }

    private boolean tryEquip(Player p, ItemStack it) {
        String n = it.getType().name();
        if (n.endsWith("_HELMET") && p.getInventory().getHelmet() == null) p.getInventory().setHelmet(it);
        else if (n.endsWith("_CHESTPLATE") && p.getInventory().getChestplate() == null) p.getInventory().setChestplate(it);
        else if (n.endsWith("_LEGGINGS") && p.getInventory().getLeggings() == null) p.getInventory().setLeggings(it);
        else if (n.endsWith("_BOOTS") && p.getInventory().getBoots() == null) p.getInventory().setBoots(it);
        else return false;
        return true;
    }

    /** Schleichen + Rechtsklick: alles ins Inventar, Rüstung wird direkt angezogen. */
    private void quickLoot(Player p, Grave g) {
        List<ItemStack> remain = new ArrayList<>();
        for (ItemStack it : g.items) {
            if (tryEquip(p, it)) continue;
            remain.addAll(p.getInventory().addItem(it).values());
        }
        g.items.clear();
        g.items.addAll(remain);
        if (remain.isEmpty()) {
            if (g.xp > 0) p.giveExp(g.xp);
            g.xp = 0;
            remove(g, false);
            p.sendMessage("§aDu hast alles aus dem Grab genommen.");
        } else {
            save(false);
            p.sendMessage("§eDein Inventar ist voll. Der Rest bleibt im Grab.");
        }
        p.playSound(p.getLocation(), "entity.item.pickup", 0.8f, 1.0f);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Holder)) return;
        int size = e.getView().getTopInventory().getSize();
        InventoryAction a = e.getAction();
        boolean inTop = e.getRawSlot() >= 0 && e.getRawSlot() < size;
        if (inTop) {
            if (a == InventoryAction.PLACE_ALL || a == InventoryAction.PLACE_ONE || a == InventoryAction.PLACE_SOME
                    || a == InventoryAction.SWAP_WITH_CURSOR || a == InventoryAction.HOTBAR_SWAP
                    || a == InventoryAction.HOTBAR_MOVE_AND_READD || a == InventoryAction.CLONE_STACK
                    || a == InventoryAction.UNKNOWN || e.getClick() == ClickType.SWAP_OFFHAND) {
                e.setCancelled(true);
            }
        } else if (a == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            e.setCancelled(true); // nichts ins Grab legen
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Holder)) return;
        int size = e.getView().getTopInventory().getSize();
        for (int slot : e.getRawSlots()) {
            if (slot < size) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h)) return;
        Grave g = byId.get(h.graveId);
        if (g == null) return;
        Inventory inv = e.getInventory();
        if (inv.getViewers().size() > 1) return; // jemand anderes schaut noch hinein

        g.items.clear();
        for (ItemStack it : inv.getContents()) {
            if (it != null && !it.getType().isAir()) g.items.add(it);
        }
        openInv.remove(g.id);
        if (g.items.isEmpty()) {
            if (g.xp > 0 && e.getPlayer() instanceof Player p) p.giveExp(g.xp);
            g.xp = 0;
            remove(g, false);
        } else {
            save(false);
        }
    }

    // ------------------------------------------------------------------
    // Entfernen
    // ------------------------------------------------------------------

    private void remove(Grave g, boolean dropItems) {
        byPos.remove(g.pos);
        byId.remove(g.id);
        Inventory inv = openInv.remove(g.id);
        if (inv != null) {
            g.items.clear();
            for (ItemStack it : inv.getContents()) if (it != null && !it.getType().isAir()) g.items.add(it);
            for (HumanEntity v : new ArrayList<>(inv.getViewers())) v.closeInventory();
        }
        removeHolo(g);
        World w = Bukkit.getWorld(g.pos.world());
        if (w != null) {
            Block b = w.getBlockAt(g.pos.x(), g.pos.y(), g.pos.z());
            if (b.getType() == Material.PLAYER_HEAD) b.setType(Material.AIR);
            if (dropItems) {
                Location l = b.getLocation().add(0.5, 0.5, 0.5);
                for (ItemStack it : g.items) w.dropItemNaturally(l, it);
                if (g.xp > 0) {
                    final int xp = g.xp;
                    w.spawn(l, ExperienceOrb.class, o -> o.setExperience(xp));
                }
            }
        }
        g.items.clear();
        save(false);
    }

    /** Besitzer und Operatoren können das Grab abbauen: der Loot fällt dann auf den Boden. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBreak(BlockBreakEvent e) {
        if (byPos.isEmpty()) return;
        Grave g = byPos.get(pos(e.getBlock()));
        if (g == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (g.owner.equals(p.getUniqueId()) || isAdmin(p)) {
            remove(g, true);
            p.sendMessage("§7Das Grab wurde aufgelöst, der Inhalt liegt auf dem Boden.");
        } else {
            p.sendMessage("§cDas ist das Grab von §f" + g.ownerName + "§c.");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        if (!byPos.isEmpty()) e.blockList().removeIf(b -> byPos.containsKey(pos(b)));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        if (!byPos.isEmpty()) e.blockList().removeIf(b -> byPos.containsKey(pos(b)));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        if (!byPos.isEmpty() && byPos.containsKey(pos(e.getBlock()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (!byPos.isEmpty() && e.getToBlock().getType() == Material.PLAYER_HEAD
                && byPos.containsKey(pos(e.getToBlock()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        if (!byPos.isEmpty() && e.getBlocks().stream().anyMatch(b -> byPos.containsKey(pos(b)))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        if (!byPos.isEmpty() && e.getBlocks().stream().anyMatch(b -> byPos.containsKey(pos(b)))) e.setCancelled(true);
    }

    // ------------------------------------------------------------------
    // Befehl /grab
    // ------------------------------------------------------------------

    boolean command(CommandSender sender, String[] args) {
        UUID target;
        String name;
        if (args.length >= 1 && sender.hasPermission("farmwelt.grave.admin")) {
            Player t = Bukkit.getPlayerExact(args[0]);
            if (t == null) {
                sender.sendMessage("§cSpieler nicht gefunden (muss online sein): " + args[0]);
                return true;
            }
            target = t.getUniqueId();
            name = t.getName();
        } else if (sender instanceof Player p) {
            target = p.getUniqueId();
            name = p.getName();
        } else {
            sender.sendMessage("Benutzung: /grab <Spieler>");
            return true;
        }
        List<Grave> list = new ArrayList<>();
        for (Grave g : byId.values()) if (g.owner.equals(target)) list.add(g);
        list.sort((a, b) -> Long.compare(b.created, a.created));
        if (list.isEmpty()) {
            sender.sendMessage("§7" + name + " hat keine Gräber.");
            return true;
        }
        sender.sendMessage("§7Gräber von §f" + name + "§7 (neuestes zuerst):");
        int i = 1;
        for (Grave g : list) {
            sender.sendMessage("§8" + i++ + ". §f" + g.pos.x() + " " + g.pos.y() + " " + g.pos.z()
                    + " §8(" + g.pos.world() + ") §7" + g.items.size() + " Stacks");
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Speichern / Laden
    // ------------------------------------------------------------------

    private void load() {
        byPos.clear();
        byId.clear();
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection all = y.getConfigurationSection("graves");
        if (all == null) return;
        for (String key : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(key);
            if (s == null) continue;
            try {
                Pos pos = new Pos(s.getString("world", ""), s.getInt("x"), s.getInt("y"), s.getInt("z"));
                Grave g = new Grave(UUID.fromString(key), UUID.fromString(s.getString("owner", "")),
                        s.getString("name", "?"), pos, s.getBoolean("open", false), s.getLong("created", 0L));
                g.xp = s.getInt("xp", 0);
                ConfigurationSection items = s.getConfigurationSection("items");
                if (items != null) {
                    for (String k : items.getKeys(false)) {
                        ItemStack it = items.getItemStack(k);
                        if (it != null && !it.getType().isAir()) g.items.add(it);
                    }
                }
                byPos.put(pos, g);
                byId.put(g.id, g);
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("Ungültiger Grab-Eintrag: " + key);
            }
        }
        plugin.getLogger().info(byId.size() + " Gräber geladen.");
    }

    private void save(boolean sync) {
        YamlConfiguration y = new YamlConfiguration();
        for (Grave g : byId.values()) {
            String b = "graves." + g.id;
            y.set(b + ".owner", g.owner.toString());
            y.set(b + ".name", g.ownerName);
            y.set(b + ".world", g.pos.world());
            y.set(b + ".x", g.pos.x());
            y.set(b + ".y", g.pos.y());
            y.set(b + ".z", g.pos.z());
            y.set(b + ".open", g.open);
            y.set(b + ".created", g.created);
            y.set(b + ".xp", g.xp);
            int i = 0;
            for (ItemStack it : g.items) y.set(b + ".items." + (i++), it);
        }
        final String text = y.saveToString();
        Runnable write = () -> {
            synchronized (fileLock) {
                try {
                    plugin.getDataFolder().mkdirs();
                    File tmp = new File(file.getPath() + ".tmp");
                    Files.writeString(tmp.toPath(), text, StandardCharsets.UTF_8);
                    Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ex) {
                    plugin.getLogger().warning("graves.yml konnte nicht gespeichert werden: " + ex.getMessage());
                }
            }
        };
        if (sync || !plugin.isEnabled()) write.run();
        else Bukkit.getScheduler().runTaskAsynchronously(plugin, write);
    }
}
