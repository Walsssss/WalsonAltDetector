package walson.one.walsonAltDetector.listeners;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import walson.one.walsonAltDetector.WalsonAltDetector;

import java.net.InetAddress;
import java.net.InetSocketAddress;

public final class PlayerConnectionListener implements Listener {
    private final WalsonAltDetector plugin;
    public PlayerConnectionListener(WalsonAltDetector plugin) { this.plugin = plugin; }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        InetSocketAddress socketAddress = player.getAddress();
        if (socketAddress == null) {
            plugin.getLogger().warning("Could not retrieve address for " + player.getName());
            return;
        }
        InetAddress address = socketAddress.getAddress();
        if (address == null) {
            plugin.getLogger().warning("Could not resolve address for " + player.getName());
            return;
        }
        plugin.trackLogin(player.getName(), address.getHostAddress());
    }
}
s