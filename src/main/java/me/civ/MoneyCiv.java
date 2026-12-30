package me.civ;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.hanging.*;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class MoneyCiv extends JavaPlugin implements Listener {
    private static final long START_MONEY = 100;
    private static final long COMBAT_MS = 20_000;
    private static final long KIT_MS = 3_600_000;

    private File file;
    private YamlConfiguration data;
    private NamespacedKey wandKey;
    private final Map<UUID, Long> combatUntil = new HashMap<>();
    private final Map<UUID, UUID> lastAttacker = new HashMap<>();
    private final Map<UUID, Location[]> selections = new HashMap<>();
    private final List<Zone> zones = new ArrayList<>();
    private final List<Deal> deals = new ArrayList<>();

    record Zone(String world, int x1, int z1, int x2, int z2) {
        boolean contains(Location l) {
            return l.getWorld().getName().equals(world)
                    && l.getBlockX() >= x1 && l.getBlockX() <= x2
                    && l.getBlockZ() >= z1 && l.getBlockZ() <= z2;
        }
    }

    record Deal(Material item, int amount, long price) {}

    static class Shop implements InventoryHolder {
        Inventory inv;
        public Inventory getInventory() { return inv; }
    }

    @Override
    public void onEnable() {
        getDataFolder().mkdirs();
        file = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(file);
        wandKey = new NamespacedKey(this, "wand");
        for (String s : data.getStringList("zones")) {
            String[] p = s.split(";");
            zones.add(new Zone(p[0], Integer.parseInt(p[1]), Integer.parseInt(p[2]),
                    Integer.parseInt(p[3]), Integer.parseInt(p[4])));
        }

        // Shop prices: edit here
        deals.add(new Deal(Material.ARROW, 32, 8));
        deals.add(new Deal(Material.COBWEB, 16, 15));
        deals.add(new Deal(Material.WIND_CHARGE, 16, 20));
        deals.add(new Deal(Material.GOLDEN_APPLE, 8, 25));
        deals.add(new Deal(Material.EXPERIENCE_BOTTLE, 32, 25));
        deals.add(new Deal(Material.ENDER_PEARL, 16, 35));
        deals.add(new Deal(Material.TOTEM_OF_UNDYING, 1, 75));
        deals.add(new Deal(Material.ENCHANTED_GOLDEN_APPLE, 1, 150));
        deals.add(new Deal(Material.ELYTRA, 1, 400));
        deals.add(new Deal(Material.MACE, 1, 500));

        deals.add(new Deal(Material.RAIL, 16, 10));
        deals.add(new Deal(Material.POWERED_RAIL, 8, 15));
        deals.add(new Deal(Material.FLINT_AND_STEEL, 1, 10));
        deals.add(new Deal(Material.TNT_MINECART, 1, 30));

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::showHud, 0L, 10L);
    }

    @Override
    public void onDisable() { save(); }

    private void save() {
        data.set("zones", zones.stream()
                .map(z -> z.world + ";" + z.x1 + ";" + z.z1 + ";" + z.x2 + ";" + z.z2).toList());
        try { data.save(file); }
        catch (IOException e) { getLogger().severe("Could not save data: " + e.getMessage()); }
    }

    // ---------- money ----------
    private long money(UUID id) { return data.getLong("money." + id, START_MONEY); }

    private void setMoney(UUID id, long v) {
        data.set("money." + id, v);
        save();
    }

    private void showHud() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Component bar = Component.text("$ " + money(p.getUniqueId()), NamedTextColor.GREEN);
            if (inCombat(p)) {
                long secs = (combatUntil.get(p.getUniqueId()) - System.currentTimeMillis() + 999) / 1000;
                bar = bar.append(Component.text("   COMBAT " + secs + "s", NamedTextColor.RED));
            }
            p.sendActionBar(bar);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (!data.contains("money." + id)) setMoney(id, START_MONEY);
    }

    // ---------- combat ----------
    private boolean inCombat(Player p) {
        return combatUntil.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        if (!(e.getDamageSource().getCausingEntity() instanceof Player attacker)) return;
        if (victim.equals(attacker)) return;
        long until = System.currentTimeMillis() + COMBAT_MS;
        combatUntil.put(victim.getUniqueId(), until);
        combatUntil.put(attacker.getUniqueId(), until);
        lastAttacker.put(victim.getUniqueId(), attacker.getUniqueId());
        lastAttacker.put(attacker.getUniqueId(), victim.getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player dead = e.getEntity();
        UUID id = dead.getUniqueId();
        UUID killer = null;
        if (dead.getKiller() != null) killer = dead.getKiller().getUniqueId();
        else if (inCombat(dead)) killer = lastAttacker.get(id);
        combatUntil.remove(id);
        lastAttacker.remove(id);
        if (killer == null || killer.equals(id)) return;

        long taken = money(id) / 2;
        setMoney(id, money(id) - taken);
        setMoney(killer, money(killer) + taken);
        dead.sendMessage(Component.text("You lost $" + taken, NamedTextColor.RED));
        Player k = Bukkit.getPlayer(killer);
        if (k != null) k.sendMessage(Component.text("You took $" + taken, NamedTextColor.GREEN));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        if (inCombat(p) && !p.isDead() && e.getReason() != PlayerQuitEvent.QuitReason.KICKED) {
            p.setHealth(0);
            Bukkit.broadcast(Component.text(p.getName() + " combat logged and died.", NamedTextColor.RED));
        }
        selections.remove(p.getUniqueId());
    }

    // ---------- safe zones ----------
    private boolean entering(Location from, Location to) {
        for (Zone z : zones) if (z.contains(to) && !z.contains(from)) return true;
        return false;
    }

    private void warn(Player p) {
        p.sendMessage(Component.text("You can't enter that area while in combat!", NamedTextColor.RED));
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (inCombat(e.getPlayer()) && entering(e.getFrom(), e.getTo())) {
            e.setCancelled(true);
            warn(e.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        if (inCombat(e.getPlayer()) && entering(e.getFrom(), e.getTo())) {
            e.setCancelled(true);
            warn(e.getPlayer());
        }
    }

    @EventHandler
    public void onVehicle(VehicleMoveEvent e) {
        if (!entering(e.getFrom(), e.getTo())) return;
        for (Entity passenger : new ArrayList<>(e.getVehicle().getPassengers())) {
            if (passenger instanceof Player p && inCombat(p)) {
                p.leaveVehicle();
                p.teleport(e.getFrom());
                warn(p);
            }
        }
    }

    private boolean isWand(ItemStack i) {
        return i != null && i.hasItemMeta() && i.getItemMeta().getPersistentDataContainer().has(wandKey);
    }

    @EventHandler
    public void onWand(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        Block b = e.getClickedBlock();
        if (e.getHand() != EquipmentSlot.HAND || b == null || !p.isOp() || !isWand(e.getItem())) return;
        int corner;
        if (e.getAction() == Action.LEFT_CLICK_BLOCK) corner = 0;
        else if (e.getAction() == Action.RIGHT_CLICK_BLOCK) corner = 1;
        else return;
        e.setCancelled(true);
        selections.computeIfAbsent(p.getUniqueId(), k -> new Location[2])[corner] = b.getLocation();
        p.sendMessage(Component.text("Corner " + (corner + 1) + " set: " + b.getX() + ", " + b.getZ(), NamedTextColor.GREEN));
    }

    // lets players type //claude
    @EventHandler
    public void onSlash(PlayerCommandPreprocessEvent e) {
        String m = e.getMessage();
        if (m.equalsIgnoreCase("//claude") || m.toLowerCase().startsWith("//claude ")) e.setMessage(m.substring(1));
    }

    private void zoneCommand(Player p, String[] args) {
        if (!p.isOp()) {
            p.sendMessage(Component.text("Ops only.", NamedTextColor.RED));
            return;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        if (sub.equals("save")) {
            Location[] s = selections.get(p.getUniqueId());
            if (s == null || s[0] == null || s[1] == null || !s[0].getWorld().equals(s[1].getWorld())) {
                p.sendMessage("Set both corners in the same world first.");
                return;
            }
            zones.add(new Zone(s[0].getWorld().getName(),
                    Math.min(s[0].getBlockX(), s[1].getBlockX()), Math.min(s[0].getBlockZ(), s[1].getBlockZ()),
                    Math.max(s[0].getBlockX(), s[1].getBlockX()), Math.max(s[0].getBlockZ(), s[1].getBlockZ())));
            selections.remove(p.getUniqueId());
            save();
            p.sendMessage("Safe zone saved.");
        } else if (sub.equals("remove")) {
            boolean removed = zones.removeIf(z -> z.contains(p.getLocation()));
            save();
            p.sendMessage(removed ? "Zone removed." : "You're not standing in a zone.");
        } else {
            ItemStack wand = named(Material.WOODEN_SWORD, "Zone Wand");
            wand.editMeta(m -> m.getPersistentDataContainer()
                    .set(wandKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1));
            p.getInventory().addItem(wand);
            p.sendMessage("Left click corner 1, right click corner 2, then //claude save");
        }
    }

    // ---------- spawn protection ----------
    private boolean safe(Location l) {
        for (Zone z : zones) if (z.contains(l)) return true;
        return false;
    }

    private boolean safe(Block b) { return safe(b.getLocation()); }

    private void guard(Cancellable e, Location l, Player p) {
        if (safe(l) && (p == null || !p.isOp())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onSafeDamage(EntityDamageEvent e) {
        if (e.getCause() == EntityDamageEvent.DamageCause.KILL
                || e.getCause() == EntityDamageEvent.DamageCause.VOID) return;
        if (!(e.getEntity() instanceof Player victim)) return;
        Entity source = e.getDamageSource().getCausingEntity();
        if (safe(victim.getLocation()) || (source instanceof Player a && safe(a.getLocation())))
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { guard(e, e.getBlock().getLocation(), e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { guard(e, e.getBlock().getLocation(), e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onEmpty(PlayerBucketEmptyEvent e) { guard(e, e.getBlock().getLocation(), e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onFill(PlayerBucketFillEvent e) { guard(e, e.getBlock().getLocation(), e.getPlayer()); }

    // minecarts, crystals, boats
    @EventHandler(ignoreCancelled = true)
    public void onEntityPlace(EntityPlaceEvent e) { guard(e, e.getEntity().getLocation(), e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) { guard(e, e.getBlock().getLocation(), e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) { guard(e, e.getBlock().getLocation(), null); }

    @EventHandler(ignoreCancelled = true)
    public void onChange(EntityChangeBlockEvent e) {
        guard(e, e.getBlock().getLocation(), e.getEntity() instanceof Player p ? p : null);
    }

    @EventHandler
    public void onEntityExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::safe); }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::safe); }

    // water and lava flowing in from outside
    @EventHandler(ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (safe(e.getToBlock()) && !safe(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent e) {
        if (e.getBlock().getBlockData() instanceof Directional d
                && safe(e.getBlock().getRelative(d.getFacing())) && !safe(e.getBlock()))
            e.setCancelled(true);
    }

    private boolean pistonTouches(Block piston, List<Block> moved, BlockFace dir) {
        if (safe(piston)) return false;
        if (safe(piston.getRelative(dir))) return true;
        return moved.stream().anyMatch(b -> safe(b) || safe(b.getRelative(dir)));
    }

    @EventHandler(ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent e) {
        if (pistonTouches(e.getBlock(), e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent e) {
        if (!safe(e.getBlock()) && e.getBlocks().stream().anyMatch(this::safe)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onHangPlace(HangingPlaceEvent e) { guard(e, e.getEntity().getLocation(), e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onHangBreak(HangingBreakEvent e) {
        Player p = e instanceof HangingBreakByEntityEvent b && b.getRemover() instanceof Player r ? r : null;
        guard(e, e.getEntity().getLocation(), p);
    }

    // ---------- commands ----------
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        switch (cmd.getName()) {
            case "kit" -> kit(p);
            case "shop" -> openShop(p);
            case "claude" -> zoneCommand(p, args);
        }
        return true;
    }

    private ItemStack named(Material m, String name) {
        ItemStack i = new ItemStack(m);
        i.editMeta(meta -> meta.displayName(Component.text(name, NamedTextColor.GREEN)));
        return i;
    }

    // enchants are passed as pairs: enchantment, level
    private ItemStack gear(Material m, Object... ench) {
        ItemStack i = new ItemStack(m);
        i.addUnsafeEnchantment(Enchantment.UNBREAKING, 3);
        i.addUnsafeEnchantment(Enchantment.MENDING, 1);
        for (int n = 0; n < ench.length; n += 2)
            i.addUnsafeEnchantment((Enchantment) ench[n], (Integer) ench[n + 1]);
        return i;
    }

    private ItemStack potion(Material m, PotionType type) {
        ItemStack i = new ItemStack(m);
        i.editMeta(PotionMeta.class, meta -> meta.setBasePotionType(type));
        return i;
    }

    private void give(Player p, ItemStack item) {
        p.getInventory().addItem(item).values()
                .forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
    }

    private void wear(Player p, EquipmentSlot slot, ItemStack item) {
        if (p.getInventory().getItem(slot).getType().isAir()) p.getInventory().setItem(slot, item);
        else give(p, item);
    }

    private void kit(Player p) {
        String path = "kit." + p.getUniqueId();
        long wait = data.getLong(path) + KIT_MS - System.currentTimeMillis();
        if (wait > 0) {
            p.sendMessage(Component.text("Kit ready in " + (wait / 60000 + 1) + " min.", NamedTextColor.RED));
            return;
        }
        data.set(path, System.currentTimeMillis());
        save();

        wear(p, EquipmentSlot.HEAD, gear(Material.NETHERITE_HELMET, Enchantment.PROTECTION, 4,
                Enchantment.RESPIRATION, 3, Enchantment.AQUA_AFFINITY, 1));
        wear(p, EquipmentSlot.CHEST, gear(Material.NETHERITE_CHESTPLATE, Enchantment.PROTECTION, 4));
        wear(p, EquipmentSlot.LEGS, gear(Material.NETHERITE_LEGGINGS, Enchantment.PROTECTION, 4,
                Enchantment.SWIFT_SNEAK, 3));
        wear(p, EquipmentSlot.FEET, gear(Material.NETHERITE_BOOTS, Enchantment.PROTECTION, 4,
                Enchantment.FEATHER_FALLING, 4, Enchantment.DEPTH_STRIDER, 3));
        wear(p, EquipmentSlot.OFF_HAND, gear(Material.SHIELD));

        give(p, gear(Material.NETHERITE_SWORD, Enchantment.SHARPNESS, 5,
                Enchantment.FIRE_ASPECT, 2, Enchantment.SWEEPING_EDGE, 3));
        give(p, gear(Material.NETHERITE_AXE, Enchantment.SHARPNESS, 5, Enchantment.EFFICIENCY, 5));
        give(p, gear(Material.NETHERITE_PICKAXE, Enchantment.EFFICIENCY, 5, Enchantment.FORTUNE, 3));
        give(p, gear(Material.BOW, Enchantment.POWER, 5, Enchantment.FLAME, 1));
        give(p, gear(Material.CROSSBOW, Enchantment.QUICK_CHARGE, 3));
        give(p, new ItemStack(Material.ARROW, 64));
        give(p, new ItemStack(Material.GOLDEN_APPLE, 64));
        give(p, new ItemStack(Material.GOLDEN_CARROT, 64));
        give(p, new ItemStack(Material.ENDER_PEARL, 16));
        give(p, new ItemStack(Material.ENDER_PEARL, 16));
        give(p, new ItemStack(Material.WIND_CHARGE, 64));
        give(p, new ItemStack(Material.EXPERIENCE_BOTTLE, 64));
        give(p, new ItemStack(Material.COBWEB, 64));
        give(p, new ItemStack(Material.OBSIDIAN, 64));
        give(p, new ItemStack(Material.WATER_BUCKET));
        for (int n = 0; n < 3; n++) give(p, new ItemStack(Material.TOTEM_OF_UNDYING));
        for (int n = 0; n < 4; n++) {
            give(p, potion(Material.SPLASH_POTION, PotionType.STRONG_STRENGTH));
            give(p, potion(Material.SPLASH_POTION, PotionType.STRONG_SWIFTNESS));
        }
        for (int n = 0; n < 2; n++) give(p, potion(Material.SPLASH_POTION, PotionType.LONG_FIRE_RESISTANCE));
        p.sendMessage(Component.text("Kit claimed!", NamedTextColor.GREEN));
    }

    // ---------- shop ----------
    private void openShop(Player p) {
        Shop shop = new Shop();
        shop.inv = Bukkit.createInventory(shop, 18, Component.text("Shop", NamedTextColor.DARK_GREEN));
        for (Deal d : deals) {
            ItemStack icon = new ItemStack(d.item, d.amount);
            icon.editMeta(m -> m.lore(List.of(Component.text("$" + d.price, NamedTextColor.GREEN))));
            shop.inv.addItem(icon);
        }
        p.openInventory(shop.inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Shop)) return;
        e.setCancelled(true);
        int slot = e.getRawSlot();
        if (slot < 0 || slot >= deals.size() || !(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClick() != ClickType.LEFT) return;
        Deal d = deals.get(slot);
        long bal = money(p.getUniqueId());
        if (bal < d.price) {
            p.sendMessage(Component.text("Not enough money.", NamedTextColor.RED));
            return;
        }
        setMoney(p.getUniqueId(), bal - d.price);
        give(p, new ItemStack(d.item, d.amount));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Shop) e.setCancelled(true);
    }
}
