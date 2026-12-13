package dev.gitcraft.mixin;

import dev.gitcraft.client.GitCraft;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayerEntity.class)
abstract class PlayerSaveOrderMixin {
    @Inject(method = "writeCustomDataToNbt", at = @At("TAIL"))
    private void gitcraft$stampSave(NbtCompound data, CallbackInfo ci) {
        ServerPlayerEntity player = (ServerPlayerEntity)(Object)this;
        var saves = GitCraft.players(player.getServer());
        if (saves != null) saves.stamp(dev.gitcraft.core.AccountLinks.storage(player), data);
    }
}
