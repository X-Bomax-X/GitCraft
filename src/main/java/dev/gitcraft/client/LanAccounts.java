package dev.gitcraft.client;

import com.mojang.authlib.GameProfile;
import dev.gitcraft.core.AccountLinks;
import io.netty.channel.local.LocalAddress;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.Session;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Uuids;

import java.io.IOException;
import java.net.SocketAddress;

public final class LanAccounts {
    private LanAccounts() {}

    public static void prepare(MinecraftServer server, GameProfile profile, SocketAddress address) throws IOException {
        boolean local = address instanceof LocalAddress && server.isHost(profile);
        if (!local && server.isHost(profile)) throw new IOException(Ui.t("Ник хозяина уже занят","Host name already in use"));
        // LAN authentication is forced by LanLoginMixin. Vanilla falls back to the
        // name-derived offline UUID if session verification fails in singleplayer.
        boolean verified = local
                ? MinecraftClient.getInstance().getSession().getAccountType() != Session.AccountType.LEGACY
                : !Uuids.getOfflinePlayerUuid(profile.getName()).equals(profile.getId());
        AccountLinks.of(server).join(server, GitCraft.players(server), profile, local, verified);
    }
}
