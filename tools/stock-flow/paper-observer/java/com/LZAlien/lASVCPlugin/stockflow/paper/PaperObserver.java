package com.LZAlien.lASVCPlugin.stockflow.paper;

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
public final class PaperObserver extends JavaPlugin implements Listener {
    private final AtomicLong joins = new AtomicLong();

    @Override public void onEnable() {
        if (!Boolean.getBoolean("las.stock.paper.observer")) throw new IllegalStateException("Isolated stock flow only");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("LASLOG_STOCK_PAPER_OBSERVER_ENABLED viaVersion=" + Via.getAPI().getVersion()
                + " serverProtocol=" + Via.getAPI().getServerVersion());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        var nativeVersion = Via.getAPI().getPlayerProtocolVersion(player.getUniqueId());
        getLogger().info("LASLOG_STOCK_PAPER_JOIN name=" + player.getName() + " uuid=" + player.getUniqueId()
                + " nativeViaProtocol=" + (nativeVersion == null ? "none" : nativeVersion.getVersion())
                + " serverProtocol=" + Via.getAPI().getServerVersion() + " sequence=" + joins.incrementAndGet());
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (player.isOnline()) ((Audience) player).sendMessage(Component.text("LASLOG_STOCK_PAPER_READY"));
        }, 20);
    }
}
