import java.awt.BasicStroke
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Image
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer

class MergeGamePanel(
    private val user: UserAccount,
    private val recipeStore: RecipeStore
) : JPanel(null) {
    private companion object {
        const val GENERATOR_COOLDOWN_MS = 10_000L
    }

    private val board = Array(ROWS) { arrayOfNulls<CellItem>(COLS) }
    private val random = java.util.Random()

    private val boardX = (WINDOW_WIDTH - BOARD_WIDTH) / 2
    private val boardY = TOP_PANEL_HEIGHT + ORDER_PANEL_HEIGHT + 10

    private val topShopRect = Rectangle(WINDOW_WIDTH - OUTER_PADDING - 36, 22, 30, 30)
    private val shopButtonRect = Rectangle(boardX + 28, boardY + BOARD_HEIGHT + 62, 96, 96)
    private val hammerButtonRect = Rectangle(boardX + BOARD_WIDTH - 124, boardY + BOARD_HEIGHT + 62, 96, 96)

    private var energy = 24
    private var diamonds = 17
    private var coins = 0
    private var score = 0
    private var mergesCount = 0

    private val hintLabel = JLabel("Перетащите одинаковые предметы для объединения")

    private var dragFromRow = -1
    private var dragFromCol = -1
    private var dragItem: CellItem? = null
    private var dragX = 0
    private var dragY = 0
    private var mouseOffset = Point()

    private var mergeFx: MergeFx? = null

    private val shopIcon = loadUiImage("src/assets/магазин-no-bg-preview (carve.photos).png")
    private val hammerIcon = loadUiImage("src/assets/молоток-no-bg-preview (carve.photos).png")
    private val inventoryBg = loadUiImage("src/assets/магазин-1.png", removeBg = false)

    private val inventoryItems = MutableList<CellItem?>(15) { null }
    private var inventoryDialog: InventoryDialog? = null
    private data class OrderSpec(val targetId: String, val count: Int, val coinReward: Int, val energyReward: Int)
    private var orders = listOf<OrderSpec>()
    private var currentOrderIndex = 0
    private val orderPanelRect = Rectangle(boardX - 2, TOP_PANEL_HEIGHT + 8, BOARD_WIDTH + 4, ORDER_PANEL_HEIGHT - 6)
    private var orderSwipeStartX = -1
    private var orderSwipeActive = false
    private var orderSwipeOffsetX = 0
    private val bonusBoxRect = Rectangle(boardX - 72, TOP_PANEL_HEIGHT + 16, 60, 56)
    private var pendingBonusBoxes = 0

    private var ingredientsById = mutableMapOf<String, Ingredient>()
    private var activeIngredients = listOf<Ingredient>()
    private var itemImages = mutableMapOf<String, Image>()
    private var mergeRules = mutableMapOf<String, String?>()
    private var generatorPools = mutableMapOf<String, List<String>>()
    private var generatorImages = mutableMapOf<String, Image>()
    private var generatorLevelById = mutableMapOf<String, Int>()
    private var generatorMaxProductsById = mutableMapOf<String, Int>()
    private var generatorNextLevelById = mutableMapOf<String, String>()

    init {
        background = Color(0xFFF8EE)
        preferredSize = Dimension(WINDOW_WIDTH, WINDOW_HEIGHT)
        initHud()
        reloadDynamicData()
        loadOrCreateProgress()
        installMouseControls()
    }

    private fun reloadDynamicData() {
        val ingredients = recipeStore.loadIngredients()
        ingredientsById = ingredients.associateBy { it.id }.toMutableMap()
        itemImages = loadItemImages(ingredients)
        activeIngredients = ingredients
            .filter { it.active && itemImages.containsKey(it.id) }
            .sortedBy { it.sortOrder }
        mergeRules = recipeStore.loadRules().toMutableMap()
        val fallback = activeIngredients.take(3).map { it.id }
        val generators = recipeStore.loadGenerators().filter { it.active }
        generatorPools = generators.associate { g ->
            g.id to listOf(g.product1Id, g.product2Id, g.product3Id)
                .filter { it.isNotBlank() && isBoardIngredient(it) }
        }.toMutableMap()
        generatorLevelById = generators.associate { g -> g.id to g.level.coerceAtLeast(1) }.toMutableMap()
        generatorMaxProductsById = generators.associate { g -> g.id to g.maxProductsPerChargeCycle.coerceAtLeast(1) }.toMutableMap()
        generatorNextLevelById = generators
            .filter { !it.parentGeneratorId.isNullOrBlank() }
            .groupBy { it.parentGeneratorId!! }
            .mapValues { (_, kids) -> kids.sortedBy { it.level }.first().id }
            .toMutableMap()
        generatorImages = generators.mapNotNull { g ->
            val path = g.imagePath ?: return@mapNotNull null
            val image = loadUiImage(path) ?: return@mapNotNull null
            g.id to image
        }.toMap().toMutableMap()
        if (generatorPools.isEmpty()) generatorPools[FRUIT_GENERATOR_ID] = fallback
        buildOrders()
        cleanupBoardAndInventory()
    }

    private fun buildOrders() {
        val source = activeIngredients
        val picks = source.take(5)
        orders = picks.mapIndexed { idx, ing ->
            OrderSpec(
                targetId = ing.id,
                count = if (idx < 2) 2 else 3,
                coinReward = 120 + idx * 35,
                energyReward = 1
            )
        }
        if (orders.isEmpty()) {
            orders = listOf(OrderSpec("CHOCOLATE", 2, 170, 1))
        }
        currentOrderIndex = currentOrderIndex.coerceIn(0, orders.lastIndex)
    }

    private fun currentOrder(): OrderSpec = orders[currentOrderIndex]

    private fun switchOrder(step: Int) {
        if (orders.isEmpty()) return
        val size = orders.size
        currentOrderIndex = ((currentOrderIndex + step) % size + size) % size
        hintLabel.text = "Текущий заказ: ${itemName(currentOrder().targetId)}"
        repaint()
    }

    private fun itemName(id: String): String = ingredientsById[id]?.nameRu ?: id
    private fun itemReward(id: String): Int = ingredientsById[id]?.mergeReward ?: 10

    private fun initHud() {
        hintLabel.setBounds(OUTER_PADDING, WINDOW_HEIGHT - 28, WINDOW_WIDTH - OUTER_PADDING * 2, 18)
        hintLabel.font = Font("Segoe UI", Font.PLAIN, 11)
        hintLabel.horizontalAlignment = SwingConstants.CENTER
        hintLabel.foreground = Color(0x795548)
        hintLabel.text = "Вход: ${user.username} (${if (user.role == UserRole.ADMIN) "admin" else "player"})"
        add(hintLabel)
    }

    private fun seedBoard() {
        for (r in 0 until ROWS) for (c in 0 until COLS) board[r][c] = null
        val starter = activeIngredients.take(3)
        for (r in 0 until ROWS) {
            for (c in 0 until COLS) {
                if (starter.isNotEmpty() && random.nextFloat() < 0.35f) {
                    val pick = starter[random.nextInt(starter.size)]
                    board[r][c] = CellItem(pick.id)
                }
            }
        }
        val generatorCell = findFirstEmptyCell() ?: Point(COLS / 2, ROWS / 2)
        val firstGeneratorId = preferredStartGeneratorId()
        board[generatorCell.y][generatorCell.x] = createFruitGenerator(firstGeneratorId)
    }

    private fun loadOrCreateProgress() {
        val loaded = recipeStore.loadProgress(user.username)
        if (loaded == null) {
            seedBoard()
            saveProgress()
            return
        }
        coins = loaded.coins
        score = loaded.score
        energy = loaded.energy
        diamonds = loaded.diamonds
        mergesCount = loaded.mergesCount
        applyBoardData(loaded.boardData)
        applyInventoryData(loaded.inventoryData)
        ensureGeneratorPresent()
    }

    private fun loadItemImages(ingredients: List<Ingredient>): MutableMap<String, Image> {
        val result = mutableMapOf<String, Image>()
        ingredients.forEach { item ->
            val path = item.imagePath ?: return@forEach
            val image = loadUiImage(path) ?: return@forEach
            result[item.id] = image
        }
        return result
    }

    private fun loadUiImage(path: String, removeBg: Boolean = true): Image? {
        val file = File(path)
        if (!file.exists()) return null
        val buffered = ImageIO.read(file) ?: return null
        if (!removeBg) return buffered
        return removeSolidBackground(buffered)
    }

    private fun removeSolidBackground(source: BufferedImage): BufferedImage {
        val w = source.width
        val h = source.height
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val samples = listOf(source.getRGB(0, 0), source.getRGB(w - 1, 0), source.getRGB(0, h - 1), source.getRGB(w - 1, h - 1))
        val bgR = samples.sumOf { (it shr 16) and 0xFF } / samples.size
        val bgG = samples.sumOf { (it shr 8) and 0xFF } / samples.size
        val bgB = samples.sumOf { it and 0xFF } / samples.size
        val tolerance = 55
        for (y in 0 until h) for (x in 0 until w) {
            val argb = source.getRGB(x, y)
            val a = (argb ushr 24) and 0xFF
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            val dist = kotlin.math.abs(r - bgR) + kotlin.math.abs(g - bgG) + kotlin.math.abs(b - bgB)
            val newA = when {
                a == 0 -> 0
                dist <= tolerance -> 0
                dist <= tolerance + 35 -> ((dist - tolerance) * 255 / 35).coerceIn(0, 255)
                else -> a
            }
            out.setRGB(x, y, (newA shl 24) or (r shl 16) or (g shl 8) or b)
        }
        return out
    }

    private fun installMouseControls() {
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (orderPanelRect.contains(e.point)) {
                    orderSwipeStartX = e.x
                    orderSwipeActive = true
                    return
                }
                if (topShopRect.contains(e.point) || shopButtonRect.contains(e.point)) {
                    openInventory(); return
                }
                if (bonusBoxRect.contains(e.point)) {
                    placeBonusBoxOnBoard()
                    return
                }
                if (hammerButtonRect.contains(e.point)) {
                    hintLabel.text = "Молоток: бустер будет добавлен следующим шагом"
                    repaint(); return
                }
                val cell = cellFromPoint(e.point) ?: return
                val item = board[cell.y][cell.x] ?: return
                if (item.ingredientId == BONUS_BOX_ID) {
                    onBonusBoxClick(cell.y, cell.x)
                    return
                }
                if (item.isGenerator()) {
                    onGeneratorClick(cell.y, cell.x, item)
                    return
                }
                dragFromRow = cell.y
                dragFromCol = cell.x
                dragItem = item
                board[cell.y][cell.x] = null
                val origin = cellToPixel(cell.y, cell.x)
                mouseOffset = Point(e.x - origin.x, e.y - origin.y)
                dragX = origin.x
                dragY = origin.y
                repaint()
            }

            override fun mouseDragged(e: MouseEvent) {
                if (orderSwipeActive) {
                    val deltaX = e.x - orderSwipeStartX
                    orderSwipeOffsetX = deltaX.coerceIn(-220, 220)
                    if (kotlin.math.abs(deltaX) >= 50) {
                        if (deltaX < 0) switchOrder(1) else switchOrder(-1)
                        orderSwipeStartX = e.x
                        orderSwipeOffsetX = 0
                    }
                    repaint()
                    return
                }
                if (dragItem == null) return
                dragX = e.x - mouseOffset.x
                dragY = e.y - mouseOffset.y
                repaint()
            }

            override fun mouseReleased(e: MouseEvent) {
                if (orderSwipeActive) {
                    orderSwipeActive = false
                    orderSwipeStartX = -1
                    orderSwipeOffsetX = 0
                    repaint()
                    return
                }
                val current = dragItem ?: return
                var boardChanged = false

                if (shopButtonRect.contains(e.point)) {
                    if (putIntoInventory(current)) {
                        hintLabel.text = "${itemName(current.ingredientId)} отправлен в магазин"
                        boardChanged = true
                    } else {
                        board[dragFromRow][dragFromCol] = current
                        hintLabel.text = "Магазин заполнен"
                    }
                    resetDrag(); repaint(); return
                }

                val target = cellFromPoint(e.point)
                if (target == null) {
                    board[dragFromRow][dragFromCol] = current
                    resetDrag(); repaint(); return
                }

                val existing = board[target.y][target.x]
                if (existing == null) {
                    board[target.y][target.x] = current
                    boardChanged = true
                } else if (existing.isGenerator() && current.isGenerator()) {
                    if (existing.ingredientId == current.ingredientId) {
                        val nextId = generatorNextLevelById[existing.ingredientId]
                        if (nextId != null) {
                            val nextLevel = generatorLevelOf(nextId)
                            board[target.y][target.x] = createFruitGenerator(nextId)
                            hintLabel.text = "Генераторы объединены: L${existing.generatorLevel} + L${current.generatorLevel} -> L$nextLevel"
                            boardChanged = true
                        } else {
                            board[dragFromRow][dragFromCol] = existing
                            board[target.y][target.x] = current
                            boardChanged = true
                        }
                    } else {
                        board[dragFromRow][dragFromCol] = existing
                        board[target.y][target.x] = current
                        boardChanged = true
                    }
                } else if (existing.ingredientId == current.ingredientId) {
                    val next = mergeRules[current.ingredientId]
                    if (!next.isNullOrBlank() && isBoardIngredient(next)) {
                        board[target.y][target.x] = CellItem(next)
                        boardChanged = true
                        onMerge(next, target.y, target.x)
                    } else {
                        board[target.y][target.x] = current
                        board[dragFromRow][dragFromCol] = existing
                        boardChanged = true
                    }
                } else {
                    board[dragFromRow][dragFromCol] = existing
                    board[target.y][target.x] = current
                    boardChanged = true
                }
                if (boardChanged) {
                    completeOrdersIfPossible()
                    saveProgress()
                }
                resetDrag()
                repaint()
            }
        }
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    private fun putIntoInventory(item: CellItem): Boolean {
        val index = inventoryItems.indexOfFirst { it == null }
        if (index == -1) return false
        inventoryItems[index] = CellItem(item.ingredientId)
        inventoryDialog?.refresh()
        saveProgress()
        return true
    }

    private fun takeFromInventory(index: Int): Boolean {
        val invItem = inventoryItems.getOrNull(index) ?: return false
        val emptyCell = findFirstEmptyCell() ?: return false
        board[emptyCell.y][emptyCell.x] = invItem
        inventoryItems[index] = null
        hintLabel.text = "${itemName(invItem.ingredientId)} возвращен на поле"
        repaint()
        inventoryDialog?.refresh()
        saveProgress()
        return true
    }

    private fun findFirstEmptyCell(): Point? {
        for (r in 0 until ROWS) for (c in 0 until COLS) if (board[r][c] == null) return Point(c, r)
        return null
    }

    private fun findRandomEmptyCell(): Point? {
        val cells = mutableListOf<Point>()
        for (r in 0 until ROWS) for (c in 0 until COLS) if (board[r][c] == null) cells += Point(c, r)
        if (cells.isEmpty()) return null
        return cells[random.nextInt(cells.size)]
    }

    private fun openInventory() {
        if (inventoryDialog == null) {
            val owner = SwingUtilities.getWindowAncestor(this) as JFrame
            inventoryDialog = InventoryDialog(owner, inventoryBg, itemImages, inventoryItems) { slotIndex ->
                val ok = takeFromInventory(slotIndex)
                if (!ok) hintLabel.text = "Нет места на поле для возврата"
            }
        }
        inventoryDialog?.refresh()
        inventoryDialog?.isVisible = true
    }

    private fun onMerge(newId: String, row: Int, col: Int) {
        val reward = itemReward(newId)
        coins += reward
        score += reward * 10
        mergesCount++
        hintLabel.text = "Объединение: ${itemName(newId)}  +$reward"
        saveProgress()
        startMergeFx(row, col, Color(0xA1887F))
    }

    private fun createFruitGenerator(generatorId: String): CellItem {
        val level = generatorLevelOf(generatorId)
        val maxCharges = generatorMaxProductsOf(generatorId)
        return CellItem(
            ingredientId = generatorId,
            generatorLevel = level,
            generatorCharges = maxCharges,
            generatorMaxCharges = maxCharges,
            generatorCooldownTicks = 0,
            generatorCooldownUntilMs = 0L
        )
    }

    private fun onGeneratorClick(row: Int, col: Int, generator: CellItem) {
        val now = System.currentTimeMillis()
        refreshGeneratorCharges(generator, now)
        if (generator.generatorCharges <= 0) {
            val secondsLeft = secondsToNextCharge(generator, now)
            hintLabel.text = "Генератор восстанавливается: еще ${secondsLeft}с"
            repaint()
            return
        }

        val target = findRandomEmptyCell()
        if (target == null) {
            hintLabel.text = "Нет свободной клетки для генерации"
            repaint()
            return
        }
        val pool = generatorPools[generator.ingredientId].orEmpty().filter { isBoardIngredient(it) }
        if (pool.isEmpty()) {
            hintLabel.text = "Для генератора не настроены продукты"
            repaint()
            return
        }
        val pick = pool[random.nextInt(pool.size)]
        board[target.y][target.x] = CellItem(pick)
        generator.generatorCharges = (generator.generatorCharges - 1).coerceAtLeast(0)
        if (generator.generatorCharges < generator.generatorMaxCharges && generator.generatorCooldownUntilMs <= now) {
            generator.generatorCooldownUntilMs = now + GENERATOR_COOLDOWN_MS
        }
        if (generator.generatorCharges == 0) {
            hintLabel.text = "Сгенерирован ${itemName(pick)}. Восстановление по 1 заряду каждые 10с"
        } else {
            hintLabel.text = "Сгенерирован ${itemName(pick)}. Зарядов: ${generator.generatorCharges}/${generator.generatorMaxCharges}"
        }
        board[row][col] = generator
        completeOrdersIfPossible()
        saveProgress()
        repaint()
    }

    private fun placeBonusBoxOnBoard() {
        if (pendingBonusBoxes <= 0) {
            hintLabel.text = "Нет доступных коробок"
            repaint()
            return
        }
        val empty = findFirstEmptyCell()
        if (empty == null) {
            hintLabel.text = "Нет свободной клетки для коробки"
            repaint()
            return
        }
        board[empty.y][empty.x] = CellItem(BONUS_BOX_ID)
        pendingBonusBoxes--
        hintLabel.text = "Коробка размещена на поле"
        saveProgress()
        repaint()
    }

    private data class BonusChoice(val label: String, val apply: () -> Boolean)

    private fun onBonusBoxClick(row: Int, col: Int) {
        val choices = buildRandomBonusChoices()
        val labels = choices.map { it.label }.toTypedArray()
        val pick = JOptionPane.showOptionDialog(
            this,
            "Выберите одну награду из коробки",
            "Бонус-коробка",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.PLAIN_MESSAGE,
            null,
            labels,
            labels.firstOrNull()
        )
        if (pick < 0 || pick >= choices.size) return
        val applied = choices[pick].apply.invoke()
        if (!applied) {
            hintLabel.text = "Награда не применена: не хватает места"
            repaint()
            return
        }
        board[row][col] = null
        completeOrdersIfPossible()
        saveProgress()
        repaint()
    }

    private fun buildRandomBonusChoices(): List<BonusChoice> {
        val choices = mutableListOf<BonusChoice>()
        repeat(3) {
            when (random.nextInt(3)) {
                0 -> choices += BonusChoice("+1 энергия") {
                    energy += 1
                    hintLabel.text = "Получена энергия +1"
                    true
                }
                1 -> {
                    val pool = activeIngredients.take(3)
                    if (pool.isEmpty()) {
                        choices += BonusChoice("Фрукт недоступен") { false }
                        return@repeat
                    }
                    val ingredient = pool[random.nextInt(pool.size)]
                    choices += BonusChoice("Фрукт: ${ingredient.nameRu}") {
                        val empty = findFirstEmptyCell() ?: return@BonusChoice false
                        board[empty.y][empty.x] = CellItem(ingredient.id)
                        hintLabel.text = "Получен фрукт: ${ingredient.nameRu}"
                        true
                    }
                }
                else -> {
                    val generatorId = preferredStartGeneratorId()
                    choices += BonusChoice("Генератор") {
                        val empty = findFirstEmptyCell() ?: return@BonusChoice false
                        board[empty.y][empty.x] = createFruitGenerator(generatorId)
                        hintLabel.text = "Получен генератор"
                        true
                    }
                }
            }
        }
        return choices
    }

    private fun completeOrdersIfPossible() {
        val order = currentOrder()
        var completed = 0
        while (true) {
            val cells = findCellsByIngredient(order.targetId)
            if (cells.size < order.count) break
            for (i in 0 until order.count) {
                val p = cells[i]
                board[p.y][p.x] = null
            }
            coins += order.coinReward
            energy += order.energyReward
            if (random.nextFloat() < 0.4f) pendingBonusBoxes++
            completed++
        }
        if (completed > 0) {
            hintLabel.text = "Заказ выполнен x$completed: +${order.coinReward * completed} монет, +${order.energyReward * completed} энергия"
        }
    }

    private fun findCellsByIngredient(id: String): List<Point> {
        val cells = mutableListOf<Point>()
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val item = board[r][c] ?: continue
            if (item.ingredientId == id) cells += Point(c, r)
        }
        return cells
    }

    private fun refreshGeneratorCharges(generator: CellItem, now: Long = System.currentTimeMillis()) {
        if (generator.generatorCharges >= generator.generatorMaxCharges) {
            generator.generatorCooldownUntilMs = 0L
            return
        }
        if (generator.generatorCooldownUntilMs <= 0L) {
            generator.generatorCooldownUntilMs = now + GENERATOR_COOLDOWN_MS
            return
        }
        var nextAt = generator.generatorCooldownUntilMs
        var charges = generator.generatorCharges
        while (charges < generator.generatorMaxCharges && now >= nextAt) {
            charges++
            nextAt += GENERATOR_COOLDOWN_MS
        }
        generator.generatorCharges = charges
        generator.generatorCooldownUntilMs = if (charges >= generator.generatorMaxCharges) 0L else nextAt
    }

    private fun secondsToNextCharge(generator: CellItem, now: Long = System.currentTimeMillis()): Int {
        if (generator.generatorCharges >= generator.generatorMaxCharges) return 0
        val nextAt = if (generator.generatorCooldownUntilMs > 0L) generator.generatorCooldownUntilMs else now + GENERATOR_COOLDOWN_MS
        return ((nextAt - now).coerceAtLeast(0L) + 999L).div(1000L).toInt()
    }

    private fun startMergeFx(row: Int, col: Int, baseColor: Color) {
        mergeFx = MergeFx(row, col, baseColor, 0f)
        Timer(16, null).apply {
            addActionListener {
                val fx = mergeFx ?: run { stop(); return@addActionListener }
                fx.progress += 0.08f
                if (fx.progress >= 1.0f) {
                    mergeFx = null
                    stop()
                }
                repaint()
            }
            isRepeats = true
            start()
        }
    }

    private fun resetDrag() {
        dragFromRow = -1
        dragFromCol = -1
        dragItem = null
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val item = board[r][c] ?: continue
            if (item.isGenerator()) refreshGeneratorCharges(item)
        }
        val g2 = g as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        drawBackground(g2)
        drawTopHud(g2)
        drawOrdersPanel(g2)
        drawBoard(g2)
        drawItems(g2)
        drawDragItem(g2)
        drawMergeFx(g2)
        drawBottomButtons(g2)
    }

    private fun drawBackground(g2: Graphics2D) {
        g2.paint = GradientPaint(0f, 0f, Color(0xFFF9EE), 0f, height.toFloat(), Color(0xFFEBD7))
        g2.fillRect(0, 0, width, height)
    }

    private fun drawBoard(g2: Graphics2D) {
        g2.color = Color(0xF4E7D7)
        g2.fillRoundRect(boardX - 12, boardY - 12, BOARD_WIDTH + 24, BOARD_HEIGHT + 24, 28, 28)
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val p = cellToPixel(r, c)
            g2.paint = GradientPaint(p.x.toFloat(), p.y.toFloat(), Color(0xFFFDF9), p.x.toFloat(), (p.y + CELL_SIZE).toFloat(), Color(0xFBEFDF))
            g2.fillRoundRect(p.x, p.y, CELL_SIZE, CELL_SIZE, 16, 16)
            g2.color = Color(0xE8D5BB)
            g2.stroke = BasicStroke(2f)
            g2.drawRoundRect(p.x, p.y, CELL_SIZE, CELL_SIZE, 16, 16)
        }
    }

    private fun drawTopHud(g2: Graphics2D) {
        val y = 20
        drawBadge(g2, OUTER_PADDING, y, 60, 34, "📅 1д")
        drawBadge(g2, OUTER_PADDING + 64, y, 74, 34, "⚡ $energy")
        drawBadge(g2, OUTER_PADDING + 142, y, 82, 34, "🪙 $coins")
        drawBadge(g2, OUTER_PADDING + 228, y, 62, 34, "💎 $diamonds")
        g2.color = Color(0xF0D2A7)
        g2.fillRoundRect(topShopRect.x, topShopRect.y, topShopRect.width, topShopRect.height, 12, 12)
        g2.color = Color(0xC28C4F)
        g2.stroke = BasicStroke(2f)
        g2.drawRoundRect(topShopRect.x, topShopRect.y, topShopRect.width, topShopRect.height, 12, 12)
        g2.font = Font("Segoe UI Emoji", Font.PLAIN, 18)
        g2.drawString("🛒", topShopRect.x + 6, topShopRect.y + 23)
    }

    private fun drawOrdersPanel(g2: Graphics2D) {
        val panelX = boardX - 2
        val panelY = TOP_PANEL_HEIGHT + 8
        val panelW = BOARD_WIDTH + 4
        val panelH = ORDER_PANEL_HEIGHT - 6
        g2.color = Color(0xF7E7C9)
        g2.fillRoundRect(panelX, panelY, panelW, panelH, 18, 18)
        g2.color = Color(0xD5AF7C)
        g2.stroke = BasicStroke(2f)
        g2.drawRoundRect(panelX, panelY, panelW, panelH, 18, 18)
        g2.color = Color(0x6D4C41)
        g2.font = Font("Segoe UI", Font.BOLD, 13)
        g2.drawString("Заказы", panelX + 10, panelY + 18)
        g2.font = Font("Segoe UI", Font.BOLD, 12)
        g2.drawString("${currentOrderIndex + 1}/${orders.size}", panelX + panelW - 96, panelY + 18)
        val clip = g2.clip
        g2.clip = Rectangle(panelX + 8, panelY + 22, panelW - 16, panelH - 26)
        drawOrderCardAt(g2, currentOrderIndex, panelX + 12 + orderSwipeOffsetX, panelY)
        if (orderSwipeOffsetX < 0) {
            val next = (currentOrderIndex + 1) % orders.size
            drawOrderCardAt(g2, next, panelX + 12 + orderSwipeOffsetX + panelW, panelY)
        } else if (orderSwipeOffsetX > 0) {
            val prev = if (currentOrderIndex == 0) orders.lastIndex else currentOrderIndex - 1
            drawOrderCardAt(g2, prev, panelX + 12 + orderSwipeOffsetX - panelW, panelY)
        }
        g2.clip = clip

        g2.color = Color(0xF0D2A7)
        g2.fillRoundRect(bonusBoxRect.x, bonusBoxRect.y, bonusBoxRect.width, bonusBoxRect.height, 12, 12)
        g2.color = Color(0xC28C4F)
        g2.stroke = BasicStroke(2f)
        g2.drawRoundRect(bonusBoxRect.x, bonusBoxRect.y, bonusBoxRect.width, bonusBoxRect.height, 12, 12)
        g2.color = Color(0x6D4C41)
        g2.font = Font("Segoe UI", Font.BOLD, 18)
        g2.drawString("🎁", bonusBoxRect.x + 18, bonusBoxRect.y + 24)
        g2.font = Font("Segoe UI", Font.BOLD, 12)
        g2.drawString("x$pendingBonusBoxes", bonusBoxRect.x + 18, bonusBoxRect.y + 46)
    }

    private fun drawOrderCardAt(g2: Graphics2D, index: Int, x: Int, panelY: Int) {
        if (orders.isEmpty()) return
        val order = orders[index]
        g2.color = Color(0x6D4C41)
        g2.font = Font("Segoe UI", Font.PLAIN, 13)
        g2.drawString("${order.count} x ${itemName(order.targetId)}", x, panelY + 40)
        g2.drawString("Награда: ${order.coinReward} монет + ${order.energyReward} энергия", x + 116, panelY + 40)
        g2.font = Font("Segoe UI", Font.PLAIN, 11)
        g2.drawString("Свайпните влево/вправо для смены заказа", x, panelY + 58)
    }

    private fun drawBadge(g2: Graphics2D, x: Int, y: Int, w: Int, h: Int, text: String) {
        g2.color = Color(0xFFF4DE)
        g2.fillRoundRect(x, y, w, h, 14, 14)
        g2.color = Color(0xD5AF7C)
        g2.stroke = BasicStroke(2f)
        g2.drawRoundRect(x, y, w, h, 14, 14)
        g2.color = Color(0x5D4037)
        g2.font = Font("Segoe UI", Font.BOLD, 12)
        val fm = g2.fontMetrics
        val tx = x + w / 2 - fm.stringWidth(text) / 2
        g2.drawString(text, tx, y + 22)
    }

    private fun drawBottomButtons(g2: Graphics2D) {
        drawToolButton(g2, shopButtonRect, "Магазин", shopIcon)
        drawToolButton(g2, hammerButtonRect, "Молоток", hammerIcon)
    }

    private fun drawToolButton(g2: Graphics2D, rect: Rectangle, title: String, icon: Image?) {
        g2.color = Color(0xF0D2A7)
        g2.fillRoundRect(rect.x, rect.y, rect.width, rect.height, 24, 24)
        g2.color = Color(0xC28C4F)
        g2.stroke = BasicStroke(2f)
        g2.drawRoundRect(rect.x, rect.y, rect.width, rect.height, 24, 24)
        if (icon != null) {
            val iconInset = 10
            g2.drawImage(icon, rect.x + iconInset, rect.y + iconInset - 6, rect.width - iconInset * 2, rect.height - 30, null)
        }
        g2.color = Color(0x6D4C41)
        g2.font = Font("Segoe UI", Font.BOLD, 14)
        val fm = g2.fontMetrics
        val tx = rect.x + rect.width / 2 - fm.stringWidth(title) / 2
        g2.drawString(title, tx, rect.y + rect.height - 10)
    }

    private fun drawItems(g2: Graphics2D) {
        val orderMarks = getOrderMarkedCells()
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val item = board[r][c] ?: continue
            val p = cellToPixel(r, c)
            drawItem(g2, item, p.x, p.y, 1f)
            if (orderMarks.contains(Pair(r, c))) drawOrderCheck(g2, p.x, p.y)
        }
    }

    private fun drawDragItem(g2: Graphics2D) {
        val item = dragItem ?: return
        drawItem(g2, item, dragX, dragY, 1.06f)
    }

    private fun drawMergeFx(g2: Graphics2D) {
        val fx = mergeFx ?: return
        val p = cellToPixel(fx.row, fx.col)
        val centerX = p.x + CELL_SIZE / 2
        val centerY = p.y + CELL_SIZE / 2
        val radius = (CELL_SIZE * (0.25f + fx.progress * 0.9f)).toInt()
        val alpha = (150 * (1f - fx.progress)).toInt().coerceIn(0, 255)
        g2.color = Color(fx.color.red, fx.color.green, fx.color.blue, alpha)
        g2.stroke = BasicStroke(4f)
        g2.drawOval(centerX - radius / 2, centerY - radius / 2, radius, radius)
    }

    private fun drawItem(g2: Graphics2D, item: CellItem, x: Int, y: Int, scale: Float) {
        if (item.isGenerator()) {
            drawGenerator(g2, item, x, y, scale)
            return
        }
        if (item.ingredientId == BONUS_BOX_ID) {
            drawBonusBoxCell(g2, x, y, scale)
            return
        }
        val drawSize = (CELL_SIZE * scale).toInt()
        val offset = (drawSize - CELL_SIZE) / 2
        val px = x - offset
        val py = y - offset
        val image = itemImages[item.ingredientId]
        if (image != null) {
            val inset = (drawSize * 0.06f).toInt()
            g2.drawImage(image, px + inset, py + inset, drawSize - inset * 2, drawSize - inset * 2, null)
            return
        }
        g2.color = Color(0xA1887F)
        g2.fillRoundRect(px + 4, py + 4, drawSize - 8, drawSize - 8, 14, 14)
        g2.color = Color(255, 255, 255, 110)
        g2.drawRoundRect(px + 4, py + 4, drawSize - 8, drawSize - 8, 14, 14)
        g2.font = Font("Segoe UI", Font.BOLD, 12)
        g2.color = Color.WHITE
        val text = itemName(item.ingredientId).take(2)
        val fm = g2.fontMetrics
        val tx = px + drawSize / 2 - fm.stringWidth(text) / 2
        val ty = py + drawSize / 2 + fm.ascent / 3
        g2.drawString(text, tx, ty)
    }

    private fun drawGenerator(g2: Graphics2D, item: CellItem, x: Int, y: Int, scale: Float) {
        val drawSize = (CELL_SIZE * scale).toInt()
        val offset = (drawSize - CELL_SIZE) / 2
        val px = x - offset
        val py = y - offset
        val image = generatorImages[item.ingredientId]
        if (image != null) {
            val inset = (drawSize * 0.06f).toInt()
            g2.drawImage(image, px + inset, py + inset, drawSize - inset * 2, drawSize - inset * 2, null)
        } else {
            g2.color = Color(0xA1887F)
            g2.fillRoundRect(px + 4, py + 4, drawSize - 8, drawSize - 8, 14, 14)
            g2.color = Color(255, 255, 255, 110)
            g2.drawRoundRect(px + 4, py + 4, drawSize - 8, drawSize - 8, 14, 14)
        }
    }

    private fun ensureGeneratorPresent() {
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val item = board[r][c] ?: continue
            if (item.isGenerator()) return
        }
        val target = findFirstEmptyCell() ?: Point(COLS / 2, ROWS / 2)
        val firstGeneratorId = preferredStartGeneratorId()
        board[target.y][target.x] = createFruitGenerator(firstGeneratorId)
    }

    private fun drawBonusBoxCell(g2: Graphics2D, x: Int, y: Int, scale: Float) {
        val drawSize = (CELL_SIZE * scale).toInt()
        val offset = (drawSize - CELL_SIZE) / 2
        val px = x - offset
        val py = y - offset
        g2.color = Color(0xC28C4F)
        g2.fillRoundRect(px + 4, py + 4, drawSize - 8, drawSize - 8, 12, 12)
        g2.color = Color.WHITE
        g2.font = Font("Segoe UI", Font.BOLD, 18)
        g2.drawString("🎁", px + 10, py + 30)
    }

    private fun getOrderMarkedCells(): Set<Pair<Int, Int>> {
        val order = currentOrder()
        val marks = mutableSetOf<Pair<Int, Int>>()
        var left = order.count
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            if (left == 0) return marks
            val item = board[r][c] ?: continue
            if (item.ingredientId == order.targetId) {
                marks.add(Pair(r, c))
                left--
            }
        }
        return marks
    }

    private fun drawOrderCheck(g2: Graphics2D, cellX: Int, cellY: Int) {
        val badgeSize = 16
        val bx = cellX + CELL_SIZE - badgeSize - 2
        val by = cellY + 2
        val shape = RoundRectangle2D.Float(bx.toFloat(), by.toFloat(), badgeSize.toFloat(), badgeSize.toFloat(), 8f, 8f)
        g2.color = Color(0x35B564)
        g2.fill(shape)
        g2.color = Color.WHITE
        g2.stroke = BasicStroke(2.2f)
        g2.drawLine(bx + 4, by + 9, bx + 7, by + 12)
        g2.drawLine(bx + 7, by + 12, bx + 12, by + 5)
    }

    private fun cellFromPoint(point: Point): Point? {
        if (point.y < boardY) return null
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val p = cellToPixel(r, c)
            if (point.x >= p.x && point.x <= p.x + CELL_SIZE && point.y >= p.y && point.y <= p.y + CELL_SIZE) return Point(c, r)
        }
        return null
    }

    private fun cellToPixel(row: Int, col: Int): Point {
        val x = boardX + col * (CELL_SIZE + GAP)
        val y = boardY + row * (CELL_SIZE + GAP)
        return Point(x, y)
    }

    fun saveProgress() {
        val state = ProgressState(coins, score, energy, diamonds, mergesCount, serializeBoard(), serializeInventory())
        recipeStore.saveProgress(user.username, state)
    }

    private fun serializeBoard(): String {
        val rows = mutableListOf<String>()
        for (r in 0 until ROWS) {
            val cols = mutableListOf<String>()
            for (c in 0 until COLS) cols += serializeCell(board[r][c])
            rows += cols.joinToString(",")
        }
        return rows.joinToString(";") + ";@boxes=$pendingBonusBoxes"
    }

    private fun applyBoardData(data: String) {
        val parts = data.split(";")
        val meta = parts.firstOrNull { it.startsWith("@boxes=") }
        pendingBonusBoxes = meta?.substringAfter("=")?.toIntOrNull() ?: 0
        val rowParts = parts.filterNot { it.startsWith("@") }
        if (rowParts.size != ROWS) {
            seedBoard(); return
        }
        for (r in 0 until ROWS) {
            val colParts = rowParts[r].split(",")
            if (colParts.size != COLS) {
                seedBoard(); return
            }
            for (c in 0 until COLS) {
                val token = colParts[c]
                board[r][c] = parseCell(token)
            }
        }
        cleanupBoardAndInventory()
    }

    private fun serializeCell(cell: CellItem?): String {
        if (cell == null) return "_"
        if (!cell.isGenerator()) return cell.ingredientId
        return listOf(
            cell.ingredientId,
            cell.generatorLevel.toString(),
            cell.generatorCharges.toString(),
            cell.generatorMaxCharges.toString(),
            cell.generatorCooldownTicks.toString(),
            cell.generatorCooldownUntilMs.toString()
        ).joinToString("|")
    }

    private fun parseCell(token: String): CellItem? {
        if (token == "_") return null
        if (!token.startsWith(GENERATOR_PREFIX)) return CellItem(token)
        val parts = token.split('|')
        if (parts.size < 5) return createFruitGenerator(token)
        val level = generatorLevelOf(parts[0])
        val maxCharges = generatorMaxProductsOf(parts[0])
        val legacyTicks = parts.getOrNull(4)?.toIntOrNull() ?: 0
        val cooldownUntilMs = parts.getOrNull(5)?.toLongOrNull() ?: if (legacyTicks > 0) {
            System.currentTimeMillis() + legacyTicks * 1000L
        } else {
            0L
        }
        val restoredCharges = (parts.getOrNull(2)?.toIntOrNull() ?: maxCharges).coerceIn(0, maxCharges)
        return CellItem(
            ingredientId = parts[0],
            generatorLevel = level,
            generatorCharges = restoredCharges,
            generatorMaxCharges = maxCharges,
            generatorCooldownTicks = legacyTicks,
            generatorCooldownUntilMs = cooldownUntilMs
        )
    }

    private fun serializeInventory(): String = inventoryItems.joinToString(",") { it?.ingredientId ?: "_" }

    private fun applyInventoryData(data: String) {
        val parts = data.split(",")
        for (i in inventoryItems.indices) {
            val token = parts.getOrNull(i) ?: "_"
            inventoryItems[i] = if (token == "_") null else CellItem(token)
        }
        cleanupBoardAndInventory()
    }

    private fun isBoardIngredient(id: String): Boolean {
        if (id == BONUS_BOX_ID) return true
        if (id.startsWith(GENERATOR_PREFIX)) return true
        return itemImages.containsKey(id)
    }

    private fun cleanupBoardAndInventory() {
        val preferred = preferredStartGeneratorId()
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val item = board[r][c] ?: continue
            if (!isBoardIngredient(item.ingredientId)) {
                board[r][c] = null
                continue
            }
            if (item.isGenerator() && item.ingredientId == FRUIT_GENERATOR_ID && preferred != FRUIT_GENERATOR_ID) {
                board[r][c] = createFruitGenerator(preferred)
            }
        }
        for (i in inventoryItems.indices) {
            val item = inventoryItems[i] ?: continue
            if (!isBoardIngredient(item.ingredientId)) inventoryItems[i] = null
        }
    }

    private fun preferredStartGeneratorId(): String {
        if (generatorPools.isEmpty()) return FRUIT_GENERATOR_ID
        val ranked = generatorPools.keys.sortedWith(compareBy<String> { if (it == FRUIT_GENERATOR_ID) 1 else 0 }.thenBy { it })
        return ranked.firstOrNull() ?: FRUIT_GENERATOR_ID
    }

    private fun generatorLevelOf(generatorId: String): Int = generatorLevelById[generatorId]?.coerceAtLeast(1) ?: 1
    private fun generatorMaxProductsOf(generatorId: String): Int = generatorMaxProductsById[generatorId]?.coerceAtLeast(1) ?: 3
}
