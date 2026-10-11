package net.ledok.economy_ld.client.screen;

import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.ElytraItem;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.FlintAndSteelItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.ShearsItem;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TridentItem;

import java.util.Locale;

/** The WoW-style browse categories shared by the auction house and shop sidebars. */
enum ItemCategory {
    ALL, WEAPONS, TOOLS, ARMOR, BLOCKS, FOOD, POTIONS, ENCHANTED, MISC;

    String label() {
        return I18n.get("economy_ld.screen.auction.cat." + name().toLowerCase(Locale.ROOT));
    }

    boolean matches(ItemStack s) {
        Item i = s.getItem();
        return switch (this) {
            case ALL -> true;
            case WEAPONS -> i instanceof SwordItem || i instanceof BowItem || i instanceof CrossbowItem
                    || i instanceof TridentItem || i instanceof MaceItem;
            case TOOLS -> i instanceof DiggerItem || i instanceof FishingRodItem
                    || i instanceof ShearsItem || i instanceof FlintAndSteelItem;
            case ARMOR -> i instanceof ArmorItem || i instanceof ElytraItem || i instanceof ShieldItem;
            case BLOCKS -> i instanceof BlockItem;
            case FOOD -> s.has(DataComponents.FOOD);
            case POTIONS -> i instanceof PotionItem;
            case ENCHANTED -> s.isEnchanted() || i instanceof EnchantedBookItem;
            case MISC -> !WEAPONS.matches(s) && !TOOLS.matches(s) && !ARMOR.matches(s) && !BLOCKS.matches(s)
                    && !FOOD.matches(s) && !POTIONS.matches(s) && !ENCHANTED.matches(s);
        };
    }
}
