package dev.gitcraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.gitcraft.core.AccountLinks;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.integrated.IntegratedPlayerManager;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(IntegratedPlayerManager.class)
abstract class HostBackupMixin {
    // Keep the embedded singleplayer backup in level.dat aligned with playerdata.
    @ModifyExpressionValue(method = "savePlayerData", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/network/ServerPlayerEntity;writeNbt(Lnet/minecraft/nbt/NbtCompound;)Lnet/minecraft/nbt/NbtCompound;"))
    private NbtCompound gitcraft$backup(NbtCompound data, ServerPlayerEntity player) {
        var storage = AccountLinks.storage(player);
        if (!storage.equals(player.getUuid())) data.putUuid("UUID", storage);
        return data;
    }
}
