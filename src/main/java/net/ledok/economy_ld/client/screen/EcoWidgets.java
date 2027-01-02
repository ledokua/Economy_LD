package net.ledok.economy_ld.client.screen;

import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared helpers for the shop/auction/inbox screens (the UI itself is built on VectorLib). */
final class EcoWidgets {
    private EcoWidgets() {}

    /**
     * Compact countdown for narrow table columns. Pure function of (seconds, key, language):
     * row bindings compare the returned string to decide when to rebuild.
     */
    static String formatTime(long sec, String expiredKey) {
        if (sec <= 0) return I18n.get(expiredKey);
        if (sec < 60) return I18n.get("economy_ld.screen.time.seconds", sec);
        if (sec < 3600) return I18n.get("economy_ld.screen.time.minutes", sec / 60);
        if (sec < 86400) return I18n.get("economy_ld.screen.time.hours_minutes", sec / 3600, (sec % 3600) / 60);
        return I18n.get("economy_ld.screen.time.days_hours", sec / 86400, (sec % 86400) / 3600);
    }

    /** Merges main inventory stacks by item + components so the picker shows combined counts. */
    static List<ItemStack> mergedInventoryStacks(Inventory inventory) {
        Map<String, ItemStack> merged = new LinkedHashMap<>();
        // The 36 main slots, like the server: worn armor and the off-hand are never taken.
        for (ItemStack stack : inventory.items) {
            if (stack.isEmpty()) continue;
            String key = stack.getItem().toString() + stack.getComponentsPatch();
            ItemStack existing = merged.get(key);
            if (existing != null) {
                existing.setCount(existing.getCount() + stack.getCount());
            } else {
                merged.put(key, stack.copy());
            }
        }
        return new ArrayList<>(merged.values());
    }
}
