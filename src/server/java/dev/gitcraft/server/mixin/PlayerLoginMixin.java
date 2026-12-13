package dev.gitcraft.server.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.authlib.GameProfile;
import dev.gitcraft.server.GitCraftServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerManager;
import net.minecraft.text.Text;
import dev.gitcraft.core.AccountLinks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import java.io.IOException;
import java.net.SocketAddress;

@Mixin(PlayerManager.class)
abstract class PlayerLoginMixin {
    @Shadow public abstract MinecraftServer getServer();

    @ModifyReturnValue(method = "checkCanJoin", at = @At("RETURN"))
    private Text gitcraft$preparePlayer(Text refusal, SocketAddress address, GameProfile profile) {
        if (refusal != null) return refusal;
        try {
            var server = getServer();
            AccountLinks.of(server).join(server, GitCraftServer.PLAYERS, profile, false, server.isOnlineMode());
            return null;
        } catch (IOException e) {
            GitCraftServer.LOG.info("GitCraft: {}: {}", profile.getId(), e.getMessage());
            return Text.literal("GitCraft: " + e.getMessage());
        } catch (RuntimeException e) {
            GitCraftServer.LOG.error("Ошибка загрузки игрока {}", profile.getId(), e);
            return Text.literal("GitCraft: не удалось загрузить сохранение игрока. Обратитесь к администратору.");
        }
    }
}
