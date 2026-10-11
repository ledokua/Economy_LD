package net.ledok.economy_ld.mail;

import net.minecraft.world.item.ItemStack;

/** One attached item: {@code stack} is the item (count 1), {@code count} how many — may exceed a stack. */
public record MailAttachment(ItemStack stack, int count) {

    public MailAttachment {
        stack = stack.copyWithCount(1);
        count = Math.max(1, count);
    }

    public static MailAttachment of(ItemStack stack) {
        return new MailAttachment(stack, stack.getCount());
    }
}
