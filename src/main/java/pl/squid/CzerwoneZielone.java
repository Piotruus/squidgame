package pl.squid;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class CzerwoneZielone extends JavaPlugin implements Listener {
    private enum Stan { LOBBY, ODLICZANIE, ZIELONE, OBROT, CZERWONE }

    private Stan stan = Stan.LOBBY;
    private final Set<UUID> gracze = new LinkedHashSet<>();
    private final Set<UUID> naMecie = new LinkedHashSet<>();
    private final Map<UUID, Location> kotwice = new HashMap<>();
    private final Map<UUID, GameMode> tryby = new HashMap<>();
    private ItemDisplay lalka;
    private BukkitTask petla;
    private int tickiFazy, dlugoscFazy, tickiRundy, tickiOdliczania, liczbaNaStarcie;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        petla = getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
    }

    @Override
    public void onDisable() {
        for (UUID id : new ArrayList<>(gracze)) usun(id, true);
        if (petla != null) petla.cancel();
        usunLalke();
    }

    // ---------- komendy ----------
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p) || a.length == 0) return false;
        String k = a[0].toLowerCase(Locale.ROOT);
        if (k.equals("join")) { dolacz(p); return true; }
        if (k.equals("leave")) {
            if (gracze.contains(p.getUniqueId())) { usun(p.getUniqueId(), true); msg(p, "Opuszczasz gre."); }
            return true;
        }
        if (!p.hasPermission("squidgame.admin")) { msg(p, "Brak uprawnien."); return true; }
        switch (k) {
            case "setstart", "setmeta", "setlalka", "setspawn" -> {
                if (stan != Stan.LOBBY) { msg(p, "Najpierw zatrzymaj gre."); return true; }
                String klucz = k.substring(3);
                getConfig().set("punkty." + klucz, p.getLocation());
                saveConfig();
                if (klucz.equals("lalka")) postawLalke();
                msg(p, "Zapisano punkt: " + klucz);
            }
            case "start" -> odliczaj(p);
            case "stop" -> { koniec(false); msg(p, "Zatrzymano."); }
            case "reload" -> { reloadConfig(); msg(p, "Przeladowano."); }
            default -> { return false; }
        }
        return true;
    }

    private Location punkt(String n) { return getConfig().getLocation("punkty." + n); }

    private Location spawn() {
        Location l = punkt("spawn");
        return l != null ? l : getServer().getWorlds().get(0).getSpawnLocation();
    }

    private void msg(Player p, String t) { p.sendMessage(ChatColor.RED + "[SquidGame] " + ChatColor.WHITE + t); }

    private void dolacz(Player p) {
        if (stan != Stan.LOBBY && stan != Stan.ODLICZANIE) { msg(p, "Runda juz trwa."); return; }
        if (punkt("start") == null || punkt("meta") == null || punkt("lalka") == null) { msg(p, "Arena nie jest ustawiona."); return; }
        if (gracze.size() >= getConfig().getInt("max-graczy")) { msg(p, "Brak miejsc."); return; }
        if (p.isInsideVehicle() || p.isDead() || !gracze.add(p.getUniqueId())) return;
        tryby.put(p.getUniqueId(), p.getGameMode());
        p.setGameMode(GameMode.ADVENTURE);
        p.setFlying(false);
        p.setAllowFlight(false);
        p.setGliding(false);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        Location l = punkt("start").clone();
        Vector bok = kierunek().crossProduct(new Vector(0, 1, 0));
        double pol = getConfig().getDouble("polowa-szerokosci") - 2;
        l.add(bok.multiply(ThreadLocalRandom.current().nextDouble(-pol, pol)));
        l.setDirection(kierunek());
        p.teleport(l);
        druzyna().addEntry(p.getName());
        msg(p, "Dolaczyles (" + gracze.size() + ").");
        if (stan == Stan.LOBBY && gracze.size() >= getConfig().getInt("min-graczy")) odliczaj(p);
    }

    private Team druzyna() {
        var board = getServer().getScoreboardManager().getMainScoreboard();
        Team t = board.getTeam("sg_gracze");
        if (t == null) t = board.registerNewTeam("sg_gracze");
        t.setOption(Team.Option.COLLISION_RULE, Team.OptionStatus.NEVER);
        return t;
    }

    private void odliczaj(Player kto) {
        if (stan != Stan.LOBBY || gracze.isEmpty()) { msg(kto, "Nie mozna teraz wystartowac."); return; }
        stan = Stan.ODLICZANIE;
        tickiOdliczania = getConfig().getInt("odliczanie-sekund") * 20;
        postawLalke();
    }

    // ---------- petla gry ----------
    private void tick() {
        if (stan == Stan.LOBBY) return;
        if (stan == Stan.ODLICZANIE) {
            if (gracze.isEmpty()) { koniec(false); return; }
            if (tickiOdliczania % 20 == 0) tytul(ChatColor.YELLOW + "" + (tickiOdliczania / 20), "Przygotuj sie");
            if (tickiOdliczania-- <= 0) {
                liczbaNaStarcie = gracze.size();
                tickiRundy = getConfig().getInt("czas-rundy-sekund") * 20;
                zielone();
            }
            return;
        }
        tickiRundy--;
        tickiFazy++;
        int obrot = Math.max(1, getConfig().getInt("obrot-tickow"));
        if (stan == Stan.ZIELONE && tickiFazy >= dlugoscFazy) {
            stan = Stan.OBROT;
            tickiFazy = 0;
            tytul(ChatColor.YELLOW + "UWAGA!", "");
        } else if (stan == Stan.OBROT) {
            obrocLalke(180f - 180f * Math.min(1f, (float) tickiFazy / obrot));
            if (tickiFazy % 4 == 0) dzwiek(Sound.BLOCK_NOTE_BLOCK_HAT, 1.5f);
            if (tickiFazy >= obrot) {
                stan = Stan.CZERWONE;
                tickiFazy = 0;
                dlugoscFazy = losuj("czerwone-sekund");
                kotwice.clear();
                tytul(ChatColor.RED + "CZERWONE", "Stoj!");
                dzwiek(Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f);
            }
        } else if (stan == Stan.CZERWONE) {
            if (tickiFazy > getConfig().getInt("tolerancja-tickow")) sprawdzRuch();
            if (tickiFazy >= dlugoscFazy + getConfig().getInt("tolerancja-tickow")) zielone();
        }
        sprawdzPozycje();
        for (Player p : online()) {
            p.sendActionBar(net.kyori.adventure.text.Component.text("Czas: " + Math.max(0, tickiRundy / 20) + " s"));
        }
        if (stan != Stan.LOBBY && (tickiRundy <= 0 || naMecie.containsAll(gracze))) koniec(true);
    }

    private void zielone() {
        stan = Stan.ZIELONE;
        tickiFazy = 0;
        dlugoscFazy = losuj("zielone-sekund");
        kotwice.clear();
        obrocLalke(180f);
        tytul(ChatColor.GREEN + "ZIELONE", "Biegnij!");
        dzwiek(Sound.BLOCK_NOTE_BLOCK_PLING, 1.2f);
    }

    private int losuj(String klucz) {
        List<Integer> z = getConfig().getIntegerList(klucz);
        return ThreadLocalRandom.current().nextInt(z.get(0) * 20, z.get(1) * 20 + 1);
    }

    private void sprawdzRuch() {
        for (Player p : online()) {
            UUID id = p.getUniqueId();
            if (naMecie.contains(id)) continue;
            Location teraz = p.getLocation();
            Location kotwica = kotwice.get(id);
            if (kotwica == null || !widzi(p)) { kotwice.put(id, teraz); continue; }
            if (kotwica.getWorld() != teraz.getWorld() || kotwica.distance(teraz) > getConfig().getDouble("prog-ruchu")) {
                eliminuj(p, "Ruszyles sie!");
            }
        }
    }

    private boolean widzi(Player p) {
        Location oko = punkt("lalka").clone().add(0, getConfig().getDouble("wysokosc-oczu-lalki"), 0);
        if (oko.getWorld() != p.getWorld()) return false;
        Vector bok = kierunek().crossProduct(new Vector(0, 1, 0)).multiply(0.28);
        double h = p.getHeight();
        for (double y : new double[]{0.15, h * 0.5, h - 0.1}) {
            for (int i = -1; i <= 1; i++) {
                Location cel = p.getLocation().add(bok.clone().multiply(i)).add(0, y, 0);
                Vector d = cel.toVector().subtract(oko.toVector());
                double dl = d.length();
                if (dl < 0.5) return true;
                if (oko.getWorld().rayTraceBlocks(oko, d.normalize(), dl, FluidCollisionMode.NEVER, true) == null) return true;
            }
        }
        return false;
    }

    private Vector kierunek() {
        Vector v = punkt("meta").toVector().subtract(punkt("start").toVector());
        return v.setY(0).normalize();
    }

    private void sprawdzPozycje() {
        Location start = punkt("start");
        Vector dir = kierunek();
        double dl = punkt("meta").toVector().subtract(start.toVector()).setY(0).length();
        for (Player p : online()) {
            if (naMecie.contains(p.getUniqueId())) continue;
            if (p.getWorld() != start.getWorld()) { eliminuj(p, "Opusciles arene."); continue; }
            Vector w = p.getLocation().toVector().subtract(start.toVector()).setY(0);
            double przod = w.dot(dir);
            double bok = w.clone().subtract(dir.clone().multiply(przod)).length();
            if (bok > getConfig().getDouble("polowa-szerokosci") || przod < -12) { eliminuj(p, "Opusciles arene."); continue; }
            if (przod >= dl) {
                naMecie.add(p.getUniqueId());
                msg(p, "Dotarles do mety! Miejsce: " + naMecie.size());
                p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
                if (naMecie.size() == 1) nagroda("pierwszy", p.getName());
                else nagroda("meta", p.getName());
            }
        }
    }

    private void eliminuj(Player p, String powod) {
        p.getWorld().spawnParticle(Particle.FLAME, p.getLocation().add(0, 1, 0), 30, 0.3, 0.5, 0.3, 0.05);
        p.playSound(p.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_BLAST, 1f, 0.6f);
        msg(p, "Odpadasz! " + powod);
        if (liczbaNaStarcie >= 5) nagroda("udzial", p.getName());
        usun(p.getUniqueId(), true);
    }

    private void usun(UUID id, boolean naSpawn) {
        gracze.remove(id);
        naMecie.remove(id);
        kotwice.remove(id);
        GameMode tryb = tryby.remove(id);
        Player p = getServer().getPlayer(id);
        if (p == null) return;
        druzyna().removeEntry(p.getName());
        if (tryb != null) p.setGameMode(tryb);
        if (naSpawn) p.teleport(spawn());
    }

    private void koniec(boolean wyniki) {
        if (wyniki) {
            String kto = naMecie.isEmpty() ? "nikt" : getServer().getOfflinePlayer(naMecie.iterator().next()).getName();
            getServer().broadcastMessage(ChatColor.GOLD + "[SquidGame] Koniec! Wygrywa: " + kto);
            for (Player p : online()) if (!naMecie.contains(p.getUniqueId())) eliminuj(p, "Koniec czasu.");
        }
        stan = Stan.LOBBY;
        for (UUID id : new ArrayList<>(gracze)) usun(id, true);
        naMecie.clear();
        obrocLalke(0f);
    }

    private void nagroda(String typ, String nick) {
        for (String cmd : getConfig().getStringList("nagrody." + typ)) {
            getServer().dispatchCommand(getServer().getConsoleSender(), cmd.replace("%player%", nick));
        }
    }

    private List<Player> online() {
        List<Player> l = new ArrayList<>();
        for (UUID id : gracze) { Player p = getServer().getPlayer(id); if (p != null) l.add(p); }
        return l;
    }

    private void tytul(String a, String b) { for (Player p : online()) p.sendTitle(a, b, 0, 25, 5); }

    private void dzwiek(Sound s, float ton) { for (Player p : online()) p.playSound(p.getLocation(), s, 1f, ton); }

    // ---------- lalka ----------
    private void postawLalke() {
        usunLalke();
        Location l = punkt("lalka");
        if (l == null) return;
        float skala = (float) getConfig().getDouble("skala-lalki");
        Location poz = l.clone();
        poz.setPitch(0);
        l.getChunk().addPluginChunkTicket(this);
        java.util.function.Consumer<ItemDisplay> ustaw = d -> {
            ItemStack it = new ItemStack(Material.PAPER);
            ItemMeta m = it.getItemMeta();
            m.setCustomModelData(getConfig().getInt("custom-model-data"));
            it.setItemMeta(m);
            d.setItemStack(it);
            d.setPersistent(false);
            d.setViewRange(4f);
            // model ma srodek w polowie bloku, wiec podnosimy o polowe skali
            d.setTransformation(new Transformation(new Vector3f(0, skala / 2f, 0), new Quaternionf(),
                    new Vector3f(skala, skala, skala), new Quaternionf()));
        };
        lalka = l.getWorld().spawn(poz, ItemDisplay.class, ustaw);
        obrocLalke(0f);
    }

    /** 0 = patrzy na graczy, 180 = tylem */
    private void obrocLalke(float kat) {
        if (lalka == null || !lalka.isValid() || punkt("start") == null || punkt("lalka") == null) return;
        Vector d = punkt("start").toVector().subtract(punkt("lalka").toVector());
        float yaw = (float) Math.toDegrees(Math.atan2(-d.getX(), d.getZ()));
        lalka.setRotation(yaw + kat + (float) getConfig().getDouble("korekta-obrotu"), 0);
    }

    private void usunLalke() {
        if (lalka != null) lalka.remove();
        lalka = null;
        Location l = punkt("lalka");
        if (l != null && l.getWorld() != null) l.getChunk().removePluginChunkTicket(this);
    }

    // ---------- blokady ----------
    private boolean gra(Entity e) { return gracze.contains(e.getUniqueId()); }

    @EventHandler public void quit(PlayerQuitEvent e) { if (gra(e.getPlayer())) usun(e.getPlayer().getUniqueId(), true); }
    @EventHandler public void smierc(PlayerDeathEvent e) { if (gra(e.getEntity())) usun(e.getEntity().getUniqueId(), false); }
    @EventHandler public void obrazenia(EntityDamageEvent e) { if (gra(e.getEntity())) e.setCancelled(true); }
    @EventHandler public void uzycie(PlayerInteractEvent e) { if (gra(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void wyrzut(PlayerDropItemEvent e) { if (gra(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void elytra(EntityToggleGlideEvent e) { if (e.isGliding() && gra(e.getEntity())) e.setCancelled(true); }
    @EventHandler public void teleport(PlayerTeleportEvent e) {
        var c = e.getCause();
        if (gra(e.getPlayer()) && (c == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                || c == PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT)) e.setCancelled(true);
    }
    @EventHandler public void linia(PlayerMoveEvent e) {
        // przed startem nie wolno przejsc linii
        if (stan != Stan.ODLICZANIE && stan != Stan.LOBBY) return;
        if (!gra(e.getPlayer()) || e.getTo() == null) return;
        Vector w = e.getTo().toVector().subtract(punkt("start").toVector());
        if (w.setY(0).dot(kierunek()) > 0.5) e.setCancelled(true);
    }
}
