import java.sql.Connection
import java.sql.DriverManager

interface RecipeStore {
    fun loadIngredients(): List<Ingredient>
    fun saveIngredient(ingredient: Ingredient)
    fun loadGenerators(): List<GeneratorConfig>
    fun saveGenerator(generator: GeneratorConfig)
    fun deleteGenerator(generatorId: String)
    fun loadRules(): Map<String, String?>
    fun saveRule(fromId: String, toId: String?)
    fun deleteRule(fromId: String)
    fun loadProgress(username: String): ProgressState?
    fun saveProgress(username: String, state: ProgressState)
}

class PostgresRecipeStore(
    private val url: String,
    private val user: String,
    private val password: String
) : RecipeStore {
    init {
        ensureSchema()
        seedDefaultsIfEmpty()
        migrateLegacyAssetsToIngredients()
    }

    override fun loadIngredients(): List<Ingredient> {
        val items = mutableListOf<Ingredient>()
        connection().use { conn ->
            conn.prepareStatement(
                """
                select id, name_ru, image_path, merge_reward, sort_order, active
                from ingredients
                order by sort_order, id
                """.trimIndent()
            ).use { st ->
                val rs = st.executeQuery()
                while (rs.next()) {
                    items += Ingredient(
                        id = rs.getString("id"),
                        nameRu = rs.getString("name_ru") ?: rs.getString("id"),
                        imagePath = rs.getString("image_path"),
                        mergeReward = rs.getInt("merge_reward"),
                        sortOrder = rs.getInt("sort_order"),
                        active = rs.getBoolean("active")
                    )
                }
            }
        }
        return items
    }

    override fun saveIngredient(ingredient: Ingredient) {
        connection().use { conn ->
            conn.prepareStatement(
                """
                insert into ingredients(id, name_ru, image_path, merge_reward, sort_order, active)
                values (?, ?, ?, ?, ?, ?)
                on conflict (id) do update set
                  name_ru = excluded.name_ru,
                  image_path = excluded.image_path,
                  merge_reward = excluded.merge_reward,
                  sort_order = excluded.sort_order,
                  active = excluded.active
                """.trimIndent()
            ).use { st ->
                st.setString(1, ingredient.id)
                st.setString(2, ingredient.nameRu)
                if (ingredient.imagePath == null) st.setNull(3, java.sql.Types.VARCHAR) else st.setString(3, ingredient.imagePath)
                st.setInt(4, ingredient.mergeReward)
                st.setInt(5, ingredient.sortOrder)
                st.setBoolean(6, ingredient.active)
                st.executeUpdate()
            }
        }
    }

    override fun loadRules(): Map<String, String?> {
        val map = mutableMapOf<String, String?>()
        connection().use { conn ->
            conn.prepareStatement(
                """
                select from_item, to_item
                from merge_recipes
                order by created_at desc, from_item
                """.trimIndent()
            ).use { st ->
                val rs = st.executeQuery()
                while (rs.next()) {
                    map[rs.getString("from_item")] = rs.getString("to_item")
                }
            }
        }
        return map
    }

    override fun loadGenerators(): List<GeneratorConfig> {
        val items = mutableListOf<GeneratorConfig>()
        connection().use { conn ->
            conn.prepareStatement(
                """
                select id, name_ru, image_path, level, max_products, parent_generator_id, product1_id, product2_id, product3_id, active
                from generators
                order by id
                """.trimIndent()
            ).use { st ->
                val rs = st.executeQuery()
                while (rs.next()) {
                    items += GeneratorConfig(
                        id = rs.getString("id"),
                        nameRu = rs.getString("name_ru") ?: rs.getString("id"),
                        imagePath = rs.getString("image_path"),
                        level = (rs.getInt("level")).coerceAtLeast(1),
                        maxProductsPerChargeCycle = (rs.getInt("max_products")).coerceAtLeast(1),
                        parentGeneratorId = rs.getString("parent_generator_id"),
                        product1Id = rs.getString("product1_id"),
                        product2Id = rs.getString("product2_id"),
                        product3Id = rs.getString("product3_id"),
                        active = rs.getBoolean("active")
                    )
                }
            }
        }
        return items
    }

    override fun saveGenerator(generator: GeneratorConfig) {
        connection().use { conn ->
            conn.prepareStatement(
                """
                insert into generators(id, name_ru, image_path, level, max_products, parent_generator_id, product1_id, product2_id, product3_id, active)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (id) do update set
                  name_ru = excluded.name_ru,
                  image_path = excluded.image_path,
                  level = excluded.level,
                  max_products = excluded.max_products,
                  parent_generator_id = excluded.parent_generator_id,
                  product1_id = excluded.product1_id,
                  product2_id = excluded.product2_id,
                  product3_id = excluded.product3_id,
                  active = excluded.active
                """.trimIndent()
            ).use { st ->
                st.setString(1, generator.id)
                st.setString(2, generator.nameRu)
                if (generator.imagePath == null) st.setNull(3, java.sql.Types.VARCHAR) else st.setString(3, generator.imagePath)
                st.setInt(4, generator.level.coerceAtLeast(1))
                st.setInt(5, generator.maxProductsPerChargeCycle.coerceAtLeast(1))
                if (generator.parentGeneratorId == null) st.setNull(6, java.sql.Types.VARCHAR) else st.setString(6, generator.parentGeneratorId)
                st.setString(7, generator.product1Id)
                st.setString(8, generator.product2Id)
                st.setString(9, generator.product3Id)
                st.setBoolean(10, generator.active)
                st.executeUpdate()
            }
        }
    }

    override fun deleteGenerator(generatorId: String) {
        connection().use { conn ->
            conn.prepareStatement("delete from generators where id = ?").use { st ->
                st.setString(1, generatorId)
                st.executeUpdate()
            }
        }
    }

    override fun saveRule(fromId: String, toId: String?) {
        connection().use { conn ->
            conn.prepareStatement(
                """
                insert into merge_recipes(from_item, to_item) values (?, ?)
                on conflict (from_item) do update set to_item = excluded.to_item
                """.trimIndent()
            ).use { st ->
                st.setString(1, fromId)
                if (toId == null) st.setNull(2, java.sql.Types.VARCHAR) else st.setString(2, toId)
                st.executeUpdate()
            }
        }
    }

    override fun deleteRule(fromId: String) {
        connection().use { conn ->
            conn.prepareStatement("delete from merge_recipes where from_item = ?").use { st ->
                st.setString(1, fromId)
                st.executeUpdate()
            }
        }
    }

    override fun loadProgress(username: String): ProgressState? {
        connection().use { conn ->
            conn.prepareStatement(
                """
                select coins, score, energy, diamonds, merges_count, board_data, inventory_data
                from user_progress where username = ?
                """.trimIndent()
            ).use { st ->
                st.setString(1, username)
                val rs = st.executeQuery()
                if (!rs.next()) return null
                return ProgressState(
                    coins = rs.getInt("coins"),
                    score = rs.getInt("score"),
                    energy = rs.getInt("energy"),
                    diamonds = rs.getInt("diamonds"),
                    mergesCount = rs.getInt("merges_count"),
                    boardData = rs.getString("board_data") ?: "",
                    inventoryData = rs.getString("inventory_data") ?: ""
                )
            }
        }
    }

    override fun saveProgress(username: String, state: ProgressState) {
        connection().use { conn ->
            conn.prepareStatement(
                """
                insert into user_progress(username, coins, score, energy, diamonds, merges_count, board_data, inventory_data)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (username) do update set
                  coins = excluded.coins,
                  score = excluded.score,
                  energy = excluded.energy,
                  diamonds = excluded.diamonds,
                  merges_count = excluded.merges_count,
                  board_data = excluded.board_data,
                  inventory_data = excluded.inventory_data
                """.trimIndent()
            ).use { st ->
                st.setString(1, username)
                st.setInt(2, state.coins)
                st.setInt(3, state.score)
                st.setInt(4, state.energy)
                st.setInt(5, state.diamonds)
                st.setInt(6, state.mergesCount)
                st.setString(7, state.boardData)
                st.setString(8, state.inventoryData)
                st.executeUpdate()
            }
        }
    }

    private fun ensureSchema() {
        connection().use { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    """
                    create table if not exists ingredients (
                      id varchar(64) primary key,
                      name_ru text not null,
                      image_path text null,
                      merge_reward integer not null default 10,
                      sort_order integer not null default 0,
                      active boolean not null default true
                    )
                    """.trimIndent()
                )
                st.execute(
                    """
                    create table if not exists merge_recipes (
                      from_item varchar(64) primary key,
                      to_item varchar(64) null,
                      created_at timestamptz not null default now()
                    )
                    """.trimIndent()
                )
                st.execute("alter table merge_recipes add column if not exists created_at timestamptz not null default now()")
                st.execute(
                    """
                    create table if not exists generators (
                      id varchar(64) primary key,
                      name_ru text not null,
                      image_path text null,
                      level integer not null default 1,
                      max_products integer not null default 3,
                      parent_generator_id varchar(64) null,
                      product1_id varchar(64) not null,
                      product2_id varchar(64) not null,
                      product3_id varchar(64) not null,
                      active boolean not null default true
                    )
                    """.trimIndent()
                )
                st.execute("alter table generators add column if not exists image_path text null")
                st.execute("alter table generators add column if not exists level integer not null default 1")
                st.execute("alter table generators add column if not exists max_products integer not null default 3")
                st.execute("alter table generators add column if not exists parent_generator_id varchar(64) null")
                st.execute(
                    """
                    create table if not exists item_assets (
                      item_level varchar(64) primary key,
                      image_path text null,
                      display_name text null
                    )
                    """.trimIndent()
                )
                st.execute(
                    """
                    create table if not exists user_progress (
                      username varchar(64) primary key,
                      coins integer not null default 0,
                      score integer not null default 0,
                      energy integer not null default 24,
                      diamonds integer not null default 17,
                      merges_count integer not null default 0,
                      board_data text not null default '',
                      inventory_data text not null default ''
                    )
                    """.trimIndent()
                )
            }
        }
    }

    private fun seedDefaultsIfEmpty() {
        connection().use { conn ->
            conn.prepareStatement("select count(*) as cnt from ingredients").use { st ->
                val rs = st.executeQuery()
                if (!rs.next() || rs.getInt("cnt") > 0) return
            }
            conn.prepareStatement(
                "insert into ingredients(id, name_ru, image_path, merge_reward, sort_order, active) values (?, ?, ?, ?, ?, true)"
            ).use { st ->
                defaultIngredients().forEachIndexed { index, item ->
                    st.setString(1, item.id)
                    st.setString(2, item.nameRu)
                    if (item.imagePath == null) st.setNull(3, java.sql.Types.VARCHAR) else st.setString(3, item.imagePath)
                    st.setInt(4, item.mergeReward)
                    st.setInt(5, index)
                    st.addBatch()
                }
                st.executeBatch()
            }
            conn.prepareStatement(
                "insert into merge_recipes(from_item, to_item) values (?, ?) on conflict (from_item) do nothing"
            ).use { st ->
                val defs = defaultIngredients()
                for (i in 0 until defs.size - 1) {
                    st.setString(1, defs[i].id)
                    st.setString(2, defs[i + 1].id)
                    st.addBatch()
                }
                st.executeBatch()
            }
            val defs = defaultIngredients()
            if (defs.size >= 3) {
                conn.prepareStatement(
                    """
                    insert into generators(id, name_ru, image_path, level, max_products, parent_generator_id, product1_id, product2_id, product3_id, active)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, true)
                    on conflict (id) do nothing
                    """.trimIndent()
                ).use { st ->
                    st.setString(1, FRUIT_GENERATOR_ID)
                    st.setString(2, "Генератор фруктов")
                    st.setNull(3, java.sql.Types.VARCHAR)
                    st.setInt(4, 1)
                    st.setInt(5, 10)
                    st.setNull(6, java.sql.Types.VARCHAR)
                    st.setString(7, defs[0].id)
                    st.setString(8, defs[1].id)
                    st.setString(9, defs[2].id)
                    st.executeUpdate()
                }
            }
        }
    }

    private fun migrateLegacyAssetsToIngredients() {
        connection().use { conn ->
            conn.prepareStatement("select item_level, image_path, display_name from item_assets").use { st ->
                val rs = st.executeQuery()
                while (rs.next()) {
                    val id = rs.getString("item_level") ?: continue
                    val imagePath = rs.getString("image_path")
                    val displayName = rs.getString("display_name")
                    conn.prepareStatement(
                        """
                        update ingredients
                        set image_path = coalesce(?, image_path),
                            name_ru = coalesce(nullif(?, ''), name_ru)
                        where id = ?
                        """.trimIndent()
                    ).use { up ->
                        if (imagePath == null) up.setNull(1, java.sql.Types.VARCHAR) else up.setString(1, imagePath)
                        if (displayName == null) up.setNull(2, java.sql.Types.VARCHAR) else up.setString(2, displayName)
                        up.setString(3, id)
                        up.executeUpdate()
                    }
                }
            }
        }
    }

    private fun connection(): Connection = DriverManager.getConnection(url, user, password)
}

object RecipeStoreFactory {
    fun create(): RecipeStore {
        val dbUrl = System.getenv("MERGE_DB_URL") ?: "jdbc:postgresql://localhost:5432/merge_game"
        val dbUser = System.getenv("MERGE_DB_USER") ?: "merge_user"
        val dbPassword = System.getenv("MERGE_DB_PASSWORD") ?: "merge_pass"
        try {
            Class.forName("org.postgresql.Driver")
        } catch (e: ClassNotFoundException) {
            throw IllegalStateException(
                "PostgreSQL JDBC driver not found in classpath. Run via Gradle or add org.postgresql:postgresql to module dependencies.",
                e
            )
        }
        return PostgresRecipeStore(dbUrl, dbUser, dbPassword)
    }
}

fun defaultIngredients(): List<Ingredient> = listOf(
    Ingredient("CHOCOLATE", "Шоколад", "src/assets/choco.png", 8, 0, true),
    Ingredient("COOKIE", "Печенье", "src/assets/cock.png", 12, 1, true),
    Ingredient("APPLE", "Яблоко", null, 16, 2, true),
    Ingredient("ORANGE", "Апельсин", null, 24, 3, true),
    Ingredient("PEAR", "Груша", null, 36, 4, true),
    Ingredient("WATERMELON", "Арбуз", null, 54, 5, true),
    Ingredient("TEAPOT", "Чайник", null, 80, 6, true)
)
