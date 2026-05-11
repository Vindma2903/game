import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JPanel

class InventoryDialog(
    owner: JFrame,
    private val backgroundImage: Image?,
    private val itemImages: Map<String, Image>,
    private val inventoryItems: List<CellItem?>,
    private val onSlotDoubleClick: (Int) -> Unit
) : JDialog(owner, "Магазин", true) {

    private val panel = object : JPanel() {
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val g2 = g as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

            if (backgroundImage != null) {
                g2.drawImage(backgroundImage, 0, 0, width, height, null)
            } else {
                g2.paint = GradientPaint(0f, 0f, Color(0xF5C57D), 0f, height.toFloat(), Color(0xD97A30))
                g2.fillRect(0, 0, width, height)
            }

            val slots = getSlots()
            for (i in slots.indices) {
                val r = slots[i]
                g2.color = Color(255, 255, 255, 60)
                g2.fillRoundRect(r.x, r.y, r.width, r.height, 10, 10)
                g2.color = Color(255, 220, 160, 130)
                g2.stroke = BasicStroke(1.5f)
                g2.drawRoundRect(r.x, r.y, r.width, r.height, 10, 10)

                val item = inventoryItems[i] ?: continue
                val sprite = itemImages[item.ingredientId]
                if (sprite != null) {
                    val inset = 5
                    g2.drawImage(sprite, r.x + inset, r.y + inset, r.width - inset * 2, r.height - inset * 2, null)
                } else {
                    g2.font = Font("Segoe UI Emoji", Font.PLAIN, 30)
                    val text = item.ingredientId.take(1)
                    val fm = g2.fontMetrics
                    val tx = r.x + r.width / 2 - fm.stringWidth(text) / 2
                    val ty = r.y + r.height / 2 + fm.ascent / 3
                    g2.color = Color.WHITE
                    g2.drawString(text, tx, ty)
                }
            }
        }
    }

    init {
        val w = 350
        val h = 760
        setSize(w, h)
        setLocationRelativeTo(owner)
        isResizable = false
        contentPane = panel

        panel.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount < 2) return
                val slots = getSlots()
                val index = slots.indexOfFirst { it.contains(e.point) }
                if (index >= 0 && inventoryItems[index] != null) {
                    onSlotDoubleClick(index)
                }
            }
        })
    }

    fun refresh() {
        panel.repaint()
    }

    private fun getSlots(): List<Rectangle> {
        val cols = 5
        val rows = 3
        val slotW = 54
        val slotH = 74
        val startX = 23
        val startY = panel.height - 385
        val colGap = 6
        val rowGap = 30

        val list = mutableListOf<Rectangle>()
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val x = startX + c * (slotW + colGap)
                val y = startY + r * (slotH + rowGap)
                list.add(Rectangle(x, y, slotW, slotH))
            }
        }
        return list
    }
}



