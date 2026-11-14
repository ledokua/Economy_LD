package net.ledok.economy_ld.client.screen;

import net.ledok.economy_ld.EconomyLdMod;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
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
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * The WoW-style browse categories shared by the auction house and shop sidebars, in sidebar order.
 * <p>
 * Each category except All and Misc has an item tag, {@code economy_ld:auction_category/<name>}, so a datapack can
 * add items without a rebuild (tags reach the client with the rest of the registry data). An item belongs to exactly
 * one category: the first, in sidebar order, whose tag holds it; failing that, the first whose built-in item-class
 * check matches (weapons, tools, armor, potions, food, blocks); failing that, Misc. Spells, Accessories and Relics
 * come first, so a relic sword is a relic, not a weapon. Enchanted is the exception: it is a filter across the
 * others — anything enchanted, enchanted books, and its tag — and Misc leaves those out.
 */
enum ItemCategory {
    ALL, SPELLS, ACCESSORIES, RELICS, WEAPONS, TOOLS, ARMOR, POTIONS, FOOD, BLOCKS, ENCHANTED, MISC;

    private final @Nullable TagKey<Item> tag = switch (name()) {
        case "ALL", "MISC" -> null;
        default -> TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(EconomyLdMod.MOD_ID,
                "auction_category/" + name().toLowerCase(Locale.ROOT)));
    };

    String label() {
        return I18n.get("economy_ld.screen.auction.cat." + name().toLowerCase(Locale.ROOT));
    }

    boolean matches(ItemStack s) {
        return switch (this) {
            case ALL -> true;
            case ENCHANTED -> isEnchanted(s);
            case MISC -> of(s) == MISC && !isEnchanted(s);
            default -> of(s) == this;
        };
    }

    /** The one category an item sorts into (never All or Enchanted): tags first, then the class checks. */
    static ItemCategory of(ItemStack s) {
        for (ItemCategory c : values()) {
            if (c.sorts() && s.is(c.tag)) return c;
        }
        for (ItemCategory c : values()) {
            if (c.sorts() && c.fallback(s)) return c;
        }
        return MISC;
    }

    /** Whether items sort into this category (the ones with a tag, minus the Enchanted filter). */
    private boolean sorts() {
        return tag != null && this != ENCHANTED;
    }

    /** The built-in checks, used when no category tag holds the item. */
    private boolean fallback(ItemStack s) {
        Item i = s.getItem();
        return switch (this) {
            case WEAPONS -> i instanceof SwordItem || i instanceof BowItem || i instanceof CrossbowItem
                    || i instanceof TridentItem || i instanceof MaceItem;
            case TOOLS -> i instanceof DiggerItem || i instanceof FishingRodItem
                    || i instanceof ShearsItem || i instanceof FlintAndSteelItem;
            case ARMOR -> i instanceof ArmorItem || i instanceof ElytraItem || i instanceof ShieldItem;
            case POTIONS -> i instanceof PotionItem;
            case FOOD -> s.has(DataComponents.FOOD);
            case BLOCKS -> i instanceof BlockItem;
            default -> false;
        };
    }

    private static boolean isEnchanted(ItemStack s) {
        return s.isEnchanted() || s.getItem() instanceof EnchantedBookItem || s.is(ENCHANTED.tag);
    }
}
