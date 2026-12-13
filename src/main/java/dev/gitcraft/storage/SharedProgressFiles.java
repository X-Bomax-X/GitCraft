package dev.gitcraft.storage;

import com.llamalad7.mixinextras.sugar.Local;
import dev.gitcraft.core.AccountLinks;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.PlayerManager;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(PlayerManager.class)
abstract class SharedProgressFiles {
    @ModifyArg(method = "createStatHandler", at = @At(value = "INVOKE", ordinal = 0,
            target = "Ljava/io/File;<init>(Ljava/io/File;Ljava/lang/String;)V"), index = 1)
    private String gitcraft$stats(String original, @Local(argsOnly = true) PlayerEntity player) {
        var id = AccountLinks.storage(player);
        return id.equals(player.getUuid()) ? original : id + ".json";
    }

    @ModifyArg(method = "getAdvancementTracker", at = @At(value = "INVOKE",
            target = "Ljava/nio/file/Path;resolve(Ljava/lang/String;)Ljava/nio/file/Path;"), index = 0)
    private String gitcraft$advancements(String original, @Local(argsOnly = true) ServerPlayerEntity player) {
        var id = AccountLinks.storage(player);
        return id.equals(player.getUuid()) ? original : id + ".json";
    }
}
