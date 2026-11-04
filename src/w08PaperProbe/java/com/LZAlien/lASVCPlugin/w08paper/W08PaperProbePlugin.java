package com.LZAlien.lASVCPlugin.w08paper;

import com.viaversion.viaversion.api.Via;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Throwaway Paper observer: reports only connection facts; never authorizes proxy transfers. */
public final class W08PaperProbePlugin extends JavaPlugin implements Listener {
    private final AtomicLong joins = new AtomicLong();

    @Override public void onEnable() {
        if (!Boolean.getBoolean("las.w08.paper.probe")) throw new IllegalStateException("Isolated W08 only");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("W08_PAPER_PROBE_ENABLED viaVersion=" + Via.getAPI().getVersion()
                + " serverProtocol=" + Via.getAPI().getServerVersion());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        var nativeVersion = Via.getAPI().getPlayerProtocolVersion(player.getUniqueId());
        getLogger().info("W08_PAPER_JOIN name=" + player.getName() + " uuid=" + player.getUniqueId()
                + " nativeViaProtocol=" + (nativeVersion == null ? "none" : nativeVersion.getVersion())
                + " serverProtocol=" + Via.getAPI().getServerVersion() + " sequence=" + joins.incrementAndGet());
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (player.isOnline()) ((Audience) player).sendMessage(Component.text("W08_PAPER_READY"));
        }, 20);
    }
}
