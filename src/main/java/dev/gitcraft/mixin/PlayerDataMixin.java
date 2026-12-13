package dev.gitcraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.authlib.GameProfile;
import dev.gitcraft.client.GitCraft;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import dev.gitcraft.client.LanAccounts;

import java.io.IOException;
import java.net.SocketAddress;

@Mixin(PlayerManager.class)
abstract class PlayerDataMixin {
    @Shadow public abstract MinecraftServer getServer();

    @ModifyReturnValue(method = "checkCanJoin", at = @At("RETURN"))
    private Text gitcraft$checkPlayerSave(Text refusal, SocketAddress address, GameProfile profile) {
        if (refusal != null || !GitCraft.manages(getServer())) return refusal;
        try {
            LanAccounts.prepare(getServer(), profile, address);
            return null;
        } catch (IOException | RuntimeException e) {
            return Text.literal("GitCraft: " + e.getMessage());
        }
    }

    @ModifyExpressionValue(method = "loadPlayerData", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/SaveProperties;getPlayerData()Lnet/minecraft/nbt/NbtCompound;"))
    private NbtCompound gitcraft$matchHostData(NbtCompound embedded, ServerPlayerEntity player) {
        return GitCraft.manages(player.getServer()) ? null : embedded;
    }
}
