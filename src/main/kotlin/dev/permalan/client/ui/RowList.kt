package dev.permalan.client.ui

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.ContainerObjectSelectionList

/**
 * Centered selection list shared by the PermaLAN list screens: the scrollbar sits 6 px right of
 * the row column ([getRowWidth], set by each subclass), and [replaceEntries] swaps all rows.
 */
internal abstract class RowList<E : ContainerObjectSelectionList.Entry<E>>(
    mc: Minecraft,
    width: Int,
    height: Int,
    y: Int,
    itemHeight: Int,
)
//? if >=1.20.5 {
    : ContainerObjectSelectionList<E>(mc, width, height, y, itemHeight)
//?} else
/*    : ContainerObjectSelectionList<E>(mc, width, height, y, y + height, itemHeight)*/
{

    abstract override fun getRowWidth(): Int

    //? if >=1.21.4 {
    /*override fun scrollBarX(): Int = this.width / 2 + getRowWidth() / 2 + 6
    *///?} else
    override fun getScrollbarPosition(): Int = this.width / 2 + getRowWidth() / 2 + 6

    fun replaceEntries(entries: List<E>) {
        clearEntries()
        for (entry in entries) {
            addEntry(entry)
        }
    }
}
