package dev.gitcraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.gitcraft.client.GitCraft;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

// e4steam reads the same option when rendering, publishing and applying live LAN settings.
@Pseudo
@Mixin(targets = "link.e4steam.lan.LanSettings$Snapshot", remap = false)
abstract class E4steamCheatsMixin {
    @ModifyReturnValue(method = "allowCheats()Z", at = @At("RETURN"))
    private boolean gitcraft$allowCheats(boolean requested) {
        return requested && !GitCraft.manages(MinecraftClient.getInstance().getServer());
    }
}
