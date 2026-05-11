import java.awt.Color

const val COLS = 7
const val ROWS = 9
const val CELL_SIZE = 44
const val GAP = 6

const val OUTER_PADDING = 12
const val TOP_PANEL_HEIGHT = 98
const val ORDER_PANEL_HEIGHT = 72
const val BOTTOM_PANEL_HEIGHT = 180

const val BOARD_WIDTH = COLS * CELL_SIZE + (COLS - 1) * GAP
const val BOARD_HEIGHT = ROWS * CELL_SIZE + (ROWS - 1) * GAP
const val WINDOW_WIDTH = 390
const val WINDOW_HEIGHT = 844

data class Ingredient(
    val id: String,
    val nameRu: String,
    val imagePath: String?,
    val mergeReward: Int,
    val sortOrder: Int,
    val active: Boolean
)

data class GeneratorConfig(
    val id: String,
    val nameRu: String,
    val imagePath: String?,
    val level: Int = 1,
    val maxProductsPerChargeCycle: Int = 3,
    val parentGeneratorId: String? = null,
    val product1Id: String,
    val product2Id: String,
    val product3Id: String,
    val active: Boolean = true
)

data class CellItem(
    var ingredientId: String,
    var generatorLevel: Int = 0,
    var generatorCharges: Int = 0,
    var generatorMaxCharges: Int = 0,
    var generatorCooldownTicks: Int = 0,
    var generatorCooldownUntilMs: Long = 0L
) {
    fun isGenerator(): Boolean = ingredientId.startsWith(GENERATOR_PREFIX)
}
data class MergeFx(val row: Int, val col: Int, val color: Color, var progress: Float)

const val GENERATOR_PREFIX = "__GEN_"
const val FRUIT_GENERATOR_ID = "__GEN_FRUIT__"
const val BONUS_BOX_ID = "__BONUS_BOX__"

enum class UserRole { ADMIN, PLAYER }
data class UserAccount(val username: String, val password: String, val role: UserRole)

data class ProgressState(
    val coins: Int,
    val score: Int,
    val energy: Int,
    val diamonds: Int,
    val mergesCount: Int,
    val boardData: String,
    val inventoryData: String
)
