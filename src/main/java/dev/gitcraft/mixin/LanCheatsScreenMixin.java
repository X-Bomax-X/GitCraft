package dev.gitcraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.gitcraft.client.GitCraft;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.OpenToLanScreen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.CyclingButtonWidget;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(OpenToLanScreen.class)
abstract class LanCheatsScreenMixin {
    @Shadow private boolean allowCommands;

    @ModifyExpressionValue(method = "init", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/client/gui/widget/CyclingButtonWidget$Builder;build(IIIILnet/minecraft/text/Text;Lnet/minecraft/client/gui/widget/CyclingButtonWidget$UpdateCallback;)Lnet/minecraft/client/gui/widget/CyclingButtonWidget;"))
    private CyclingButtonWidget<Boolean> gitcraft$lockCheatsButton(CyclingButtonWidget<Boolean> button) {
        if (GitCraft.manages(MinecraftClient.getInstance().getServer())) {
            allowCommands = false;
            button.setValue(false);
            button.active = false;
            button.setTooltip(Tooltip.of(Text.literal("GitCraft отключает читы в мирах, связанных с репозиторием")));
        }
        return button;
    }
}
