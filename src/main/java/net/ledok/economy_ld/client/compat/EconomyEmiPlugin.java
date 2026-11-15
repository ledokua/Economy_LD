package net.ledok.economy_ld.client.compat;

import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.widget.Bounds;
import net.ledok.economy_ld.client.InventoryPurse;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;

/**
 * EMI support (optional, loaded only when EMI is installed): EMI's item list keeps out of the inventory purse while
 * it is open. EMI re-reads exclusion areas every frame, so opening and closing the purse re-lays its list at once.
 */
@EmiEntrypoint
public class EconomyEmiPlugin implements EmiPlugin {
    @Override
    public void register(EmiRegistry registry) {
        registry.addExclusionArea(InventoryScreen.class, (screen, consumer) -> {
            int[] bounds = InventoryPurse.emiExclusion(screen);
            if (bounds != null) {
                consumer.accept(new Bounds(bounds[0], bounds[1], bounds[2], bounds[3]));
            }
        });
    }
}
