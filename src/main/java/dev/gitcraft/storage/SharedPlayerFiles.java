package dev.gitcraft.storage;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.gitcraft.core.AccountLinks;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.world.WorldSaveHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(WorldSaveHandler.class)
abstract class SharedPlayerFiles {
    @ModifyExpressionValue(method = {"loadPlayerData", "savePlayerData"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/player/PlayerEntity;getUuidAsString()Ljava/lang/String;"))
    private String gitcraft$file(String original, PlayerEntity player) {
        var id = AccountLinks.storage(player);
        return id.equals(player.getUuid()) ? original : id.toString();
    }

    @ModifyExpressionValue(method = "loadPlayerData", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/nbt/NbtIo;readCompressed(Ljava/io/File;)Lnet/minecraft/nbt/NbtCompound;"))
    private NbtCompound gitcraft$login(NbtCompound data, PlayerEntity player) {
        if (!AccountLinks.storage(player).equals(player.getUuid())) data.putUuid("UUID", player.getUuid());
        return data;
    }

    @ModifyExpressionValue(method = "savePlayerData", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/entity/player/PlayerEntity;writeNbt(Lnet/minecraft/nbt/NbtCompound;)Lnet/minecraft/nbt/NbtCompound;"))
    private NbtCompound gitcraft$save(NbtCompound data, PlayerEntity player) {
        var id = AccountLinks.storage(player);
        if (!id.equals(player.getUuid())) data.putUuid("UUID", id);
        return data;
    }
}
