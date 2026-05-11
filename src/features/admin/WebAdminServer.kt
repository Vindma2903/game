import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64

object WebAdminServer {
    private const val ADMIN_SESSION = "merge_admin_ok"

    fun start(store: RecipeStore) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 8080), 0)

        server.createContext("/asset") { ex ->
            if (!ex.requestMethod.equals("GET", true)) {
                ex.sendResponseHeaders(405, -1)
                return@createContext
            }
            val path = parseQuery(ex.requestURI.rawQuery)["path"] ?: run {
                ex.sendResponseHeaders(400, -1)
                return@createContext
            }
            val file = resolveImageFile(path)
            if (!file.exists() || !file.isFile) {
                ex.sendResponseHeaders(404, -1)
                return@createContext
            }
            val bytes = file.readBytes()
            ex.responseHeaders.set("Content-Type", detectContentType(file.name))
            ex.responseHeaders.set("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        server.createContext("/favicon.ico") { ex -> ex.sendResponseHeaders(204, -1) }

        server.createContext("/admin/upload") { ex ->
            if (!isAuthorized(ex)) {
                redirect(ex, "/admin/login")
                return@createContext
            }
            if (!ex.requestMethod.equals("POST", true)) {
                ex.sendResponseHeaders(405, -1)
                return@createContext
            }
            val form = parseForm(ex)
            val fileName = form["fileName"]?.trim().orEmpty()
            val dataUrl = form["dataUrl"]?.trim().orEmpty()
            val saved = saveAssetFromDataUrl(fileName, dataUrl)
            val response = saved ?: ""
            val bytes = response.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.set("Content-Type", "text/plain; charset=UTF-8")
            ex.sendResponseHeaders(if (saved == null) 400 else 200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }

        server.createContext("/admin/login") { ex ->
            if (ex.requestMethod.equals("GET", true)) {
                sendHtml(ex, renderLoginPage(""))
            } else if (ex.requestMethod.equals("POST", true)) {
                val form = parseForm(ex)
                val username = form["username"]?.trim()
                val password = form["password"]?.trim()
                if (username == "admin" && password == "Admin#2026") {
                    ex.responseHeaders.add("Set-Cookie", "admin_session=$ADMIN_SESSION; Path=/; HttpOnly")
                    redirect(ex, "/admin/ingredients")
                } else {
                    sendHtml(ex, renderLoginPage("Неверный логин или пароль"))
                }
            } else ex.sendResponseHeaders(405, -1)
        }

        server.createContext("/admin") { ex ->
            if (!isAuthorized(ex)) {
                redirect(ex, "/admin/login")
                return@createContext
            }
            redirect(ex, "/admin/ingredients")
        }

        server.createContext("/admin/ingredients") { ex ->
            handleAdminPage(ex, store, "ingredients")
        }

        server.createContext("/admin/recipes") { ex ->
            handleAdminPage(ex, store, "recipes")
        }
        server.createContext("/admin/generators") { ex ->
            handleAdminPage(ex, store, "generators")
        }

        server.start()
    }

    private fun handleAdminPage(ex: HttpExchange, store: RecipeStore, page: String) {
        if (!isAuthorized(ex)) {
            redirect(ex, "/admin/login")
            return
        }
        if (ex.requestMethod.equals("GET", true)) {
            sendHtml(ex, renderPage(store, "", page))
            return
        }
        if (!ex.requestMethod.equals("POST", true)) {
            ex.sendResponseHeaders(405, -1)
            return
        }

        val form = parseForm(ex)
        val action = form["action"]?.trim().orEmpty()
        when (action) {
            "deleteIngredient" -> {
                val ingredientId = form["ingredientId"]?.trim().orEmpty()
                if (ingredientId.isBlank()) {
                    sendHtml(ex, renderPage(store, "Не выбран ингредиент для удаления", "ingredients"))
                } else {
                    val ingredientsById = store.loadIngredients().associateBy { it.id }
                    val ingredient = ingredientsById[ingredientId]
                    if (ingredient == null) {
                        sendHtml(ex, renderPage(store, "Ингредиент не найден", "ingredients"))
                        return
                    }
                    val rules = store.loadRules()
                    rules.forEach { (fromId, toId) ->
                        if (fromId == ingredientId || toId == ingredientId) {
                            store.deleteRule(fromId)
                        }
                    }
                    store.saveIngredient(ingredient.copy(active = false))
                    sendHtml(ex, renderPage(store, "Ингредиент удален: ${ingredient.nameRu}", "ingredients"))
                }
            }

            "deleteRecipe" -> {
                val fromId = form["fromId"]?.trim().orEmpty()
                if (fromId.isBlank()) {
                    sendHtml(ex, renderPage(store, "Не выбран рецепт для удаления", "recipes"))
                } else {
                    store.deleteRule(fromId)
                    sendHtml(ex, renderPage(store, "Рецепт удален", "recipes"))
                }
            }

            "createIngredient" -> {
                val name = form["ingredientName"]?.trim().orEmpty()
                val imagePath = form["ingredientPath"]?.trim().orEmpty().ifBlank { null }
                val reward = form["ingredientReward"]?.trim()?.toIntOrNull() ?: 10
                if (name.isBlank()) {
                    sendHtml(ex, renderPage(store, "Для ингредиента нужно название", "ingredients"))
                } else {
                    val ingredients = store.loadIngredients()
                    val sortOrder = ingredients.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
                    val id = generateIngredientId(name, ingredients.map { it.id }.toSet())
                    store.saveIngredient(Ingredient(id, name, imagePath, reward, sortOrder, true))
                    sendHtml(ex, renderPage(store, "Ингредиент создан: $name ($id)", "ingredients"))
                }
            }

            "createGenerator" -> {
                val name = form["generatorName"]?.trim().orEmpty()
                val imagePath = form["generatorPath"]?.trim().orEmpty().ifBlank { null }
                val level = (form["generatorLevel"]?.trim()?.toIntOrNull() ?: 1).coerceAtLeast(1)
                val maxProducts = (form["generatorMaxProducts"]?.trim()?.toIntOrNull() ?: 10).coerceAtLeast(1)
                val parentIdRaw = form["parentGeneratorId"]?.trim().orEmpty()
                val parentId = parentIdRaw.ifBlank { null }
                val allGenerators = store.loadGenerators().filter { it.active }
                val parent = parentId?.let { pid -> allGenerators.firstOrNull { it.id == pid } }
                val p1 = parent?.product1Id ?: form["product1"]?.trim().orEmpty()
                val p2 = parent?.product2Id ?: form["product2"]?.trim().orEmpty()
                val p3 = parent?.product3Id ?: form["product3"]?.trim().orEmpty()
                if (name.isBlank() || p1.isBlank() || p2.isBlank() || p3.isBlank()) {
                    sendHtml(ex, renderPage(store, "Для генератора нужны название и 3 продукта", "generators"))
                    return
                }
                val products = listOf(p1, p2, p3)
                if (products.distinct().size != 3) {
                    sendHtml(ex, renderPage(store, "Продукты генератора должны быть разными", "generators"))
                    return
                }
                if (parentId != null && parent == null) {
                    sendHtml(ex, renderPage(store, "Родительский генератор не найден", "generators"))
                    return
                }
                val resolvedLevel = parent?.let { (it.level + 1).coerceAtLeast(level) } ?: level
                val id = generateGeneratorId(name, allGenerators.map { it.id }.toSet())
                store.saveGenerator(GeneratorConfig(id, name, imagePath, resolvedLevel, maxProducts, parentId, p1, p2, p3, true))
                sendHtml(ex, renderPage(store, "Генератор создан: $name ($id)", "generators"))
            }

            "deleteGenerator" -> {
                val id = form["generatorId"]?.trim().orEmpty()
                if (id.isBlank()) {
                    sendHtml(ex, renderPage(store, "Не выбран генератор для удаления", "generators"))
                    return
                }
                store.deleteGenerator(id)
                sendHtml(ex, renderPage(store, "Генератор удален: $id", "generators"))
            }

            else -> {
                val fromMode = form["fromMode"]?.trim().orEmpty().ifBlank { "existing" }
                val toMode = form["toMode"]?.trim().orEmpty().ifBlank { "existing" }

                val items = store.loadIngredients().associateBy { it.id }.toMutableMap()

                val fromId = if (fromMode == "new") {
                    val name = form["fromNewName"]?.trim().orEmpty()
                    if (name.isBlank()) {
                        sendHtml(ex, renderPage(store, "Введите название нового источника", "recipes"))
                        return
                    }
                    val path = form["fromNewPath"]?.trim().orEmpty().ifBlank { null }
                    val reward = form["fromNewReward"]?.trim()?.toIntOrNull() ?: 10
                    val all = store.loadIngredients()
                    val sortOrder = all.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
                    val newId = generateIngredientId(name, all.map { it.id }.toSet())
                    val created = Ingredient(newId, name, path, reward, sortOrder, true)
                    store.saveIngredient(created)
                    items[newId] = created
                    newId
                } else {
                    form["from"]?.trim().orEmpty()
                }

                val toId = if (toMode == "new") {
                    val name = form["toNewName"]?.trim().orEmpty()
                    if (name.isBlank()) {
                        sendHtml(ex, renderPage(store, "Введите название нового результата", "recipes"))
                        return
                    }
                    val path = form["toNewPath"]?.trim().orEmpty().ifBlank { null }
                    val reward = form["toNewReward"]?.trim()?.toIntOrNull() ?: 10
                    val all = store.loadIngredients()
                    val sortOrder = all.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
                    val newId = generateIngredientId(name, all.map { it.id }.toSet())
                    val created = Ingredient(newId, name, path, reward, sortOrder, true)
                    store.saveIngredient(created)
                    items[newId] = created
                    newId
                } else {
                    form["to"]?.trim().orEmpty()
                }

                if (fromId.isBlank() || toId.isBlank()) {
                    sendHtml(ex, renderPage(store, "Выберите источник и результат", "recipes"))
                    return
                }

                val fromBase = items[fromId]
                val toBase = items[toId]
                if (fromBase == null || toBase == null) {
                    sendHtml(ex, renderPage(store, "Источник или результат не найдены", "recipes"))
                    return
                }

                if (fromMode == "existing") {
                    val fromName = form["fromName"]?.trim().orEmpty()
                    val fromPath = form["fromPath"]?.trim().orEmpty().ifBlank { null }
                    val fromReward = form["fromReward"]?.trim()?.toIntOrNull() ?: 10
                    store.saveIngredient(
                        fromBase.copy(
                            nameRu = if (fromName.isNotBlank()) fromName else fromBase.nameRu,
                            imagePath = fromPath ?: fromBase.imagePath,
                            mergeReward = fromReward
                        )
                    )
                }
                if (toMode == "existing") {
                    val toName = form["toName"]?.trim().orEmpty()
                    val toPath = form["toPath"]?.trim().orEmpty().ifBlank { null }
                    val toReward = form["toReward"]?.trim()?.toIntOrNull() ?: 10
                    store.saveIngredient(
                        toBase.copy(
                            nameRu = if (toName.isNotBlank()) toName else toBase.nameRu,
                            imagePath = toPath ?: toBase.imagePath,
                            mergeReward = toReward
                        )
                    )
                }
                store.saveRule(fromId, toId)
                sendHtml(ex, renderPage(store, "Сохранено: ${fromBase.nameRu} + ${fromBase.nameRu} = ${toBase.nameRu}", "recipes"))
            }
        }
    }

    private fun renderLoginPage(message: String): String = """
        <html><head><meta charset="UTF-8"><title>Admin Login</title></head>
        <body style="font-family:Segoe UI;max-width:420px;margin:60px auto;background:#fff8ee;">
          <h2>Вход в Web-админку</h2>
          <p style="color:#b42318;">$message</p>
          <form method="post" action="/admin/login">
            <div style="margin-bottom:10px;"><label>Логин:</label><br><input name="username" style="width:100%;" /></div>
            <div style="margin-bottom:10px;"><label>Пароль:</label><br><input type="password" name="password" style="width:100%;" /></div>
            <button type="submit">Войти</button>
          </form>
        </body></html>
    """.trimIndent()

    private fun renderPage(store: RecipeStore, message: String, page: String): String {
        val ingredients = store.loadIngredients().filter { it.active }
        val ingredientMap = ingredients.associateBy { it.id }
        val rules = store.loadRules()
        val generators = store.loadGenerators().filter { it.active }.sortedBy { it.id }
        val generatorsById = generators.associateBy { it.id }

        fun esc(value: String): String = value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

        val options = "<option value=''>-- выбрать --</option>" + ingredients.joinToString("") {
            "<option value='${it.id}'>${esc(it.nameRu)} (${it.id})</option>"
        }
        val generatorParentOptions = "<option value=''>-- без родителя (уровень 1) --</option>" + generators.joinToString("") {
            "<option value='${it.id}'>${esc(it.nameRu)} (${it.id}) L${it.level}</option>"
        }
        val generatorLinksJson = generators.joinToString(
            prefix = "{",
            postfix = "}",
            separator = ","
        ) { g ->
            val parent = g.parentGeneratorId?.let { "'${esc(it)}'" } ?: "null"
            "'${esc(g.id)}':{p1:'${esc(g.product1Id)}',p2:'${esc(g.product2Id)}',p3:'${esc(g.product3Id)}',level:${g.level},parent:$parent}"
        }

        val cards = rules.entries.joinToString("") { (fromId, toId) ->
            val from = ingredientMap[fromId]
            val to = toId?.let { ingredientMap[it] }
            val fromName = from?.nameRu ?: fromId
            val toName = to?.nameRu ?: "?"
            val left = imageOrPlaceholder(from?.imagePath, fromName)
            val right = imageOrPlaceholder(from?.imagePath, fromName)
            val result = imageOrPlaceholder(to?.imagePath, toName)
            """
            <div class='card'>
              <div class='recipe-line'>$left <span class='op'>+</span> $right <span class='op'>=</span> $result</div>
              <div class='caption'>${esc(fromName)} + ${esc(fromName)} = ${esc(toName)}</div>
              <form method="post" style="margin-top:8px;">
                <input type="hidden" name="action" value="deleteRecipe" />
                <input type="hidden" name="fromId" value="${esc(fromId)}" />
                <button type="submit" onclick="return confirm('Удалить рецепт для ${esc(fromName)}?')">Удалить рецепт</button>
              </form>
            </div>
            """.trimIndent()
        }

        val ingredientCards = ingredients.joinToString("") { ingredient ->
            val image = imageOrPlaceholder(ingredient.imagePath, ingredient.nameRu)
            """
            <div class='card'>
              <div class='recipe-line'>$image <div>${esc(ingredient.nameRu)}</div></div>
              <div class='caption'>ID: ${esc(ingredient.id)} | Баллы: ${ingredient.mergeReward}</div>
              <form method="post" style="margin-top:8px;">
                <input type="hidden" name="action" value="deleteIngredient" />
                <input type="hidden" name="ingredientId" value="${esc(ingredient.id)}" />
                <button type="submit" onclick="return confirm('Удалить ингредиент ${esc(ingredient.nameRu)}? Связанные рецепты тоже будут удалены.')">Удалить ингредиент</button>
              </form>
            </div>
            """.trimIndent()
        }.ifBlank { "<p>Пока нет ингредиентов.</p>" }

        val ingredientsTabClass = if (page == "ingredients") "nav active" else "nav"
        val recipesTabClass = if (page == "recipes") "nav active" else "nav"
        val generatorsTabClass = if (page == "generators") "nav active" else "nav"

        val ingredientsSection = """
              <div class='builder'>
                <h3 style="margin-top:0;">Создать ингредиент с нуля</h3>
                <form method="post" id="ingredientForm">
                  <input type="hidden" name="action" value="createIngredient" />
                  <div class='grid'>
                    <div><label>Название (рус.):</label><br><input name="ingredientName" style="width:100%;" placeholder="например Манго" /></div>
                    <div><label>Награда за merge:</label><br><input name="ingredientReward" type="number" value="10" style="width:100%;" /></div>
                    <div><label>Фото:</label><br><input type="file" id="ingredientFile" accept="image/*" /> <button type="button" onclick="uploadIngredient()">Загрузить</button><input type="hidden" name="ingredientPath" id="ingredientPath" /></div>
                  </div>
                  <button type="submit" style="margin-top:10px;">Создать ингредиент</button>
                </form>
              </div>

              <h3>Текущие ингредиенты</h3>
              $ingredientCards
        """.trimIndent()

        val recipesSection = """
              <div class='builder'>
                <h3 style="margin-top:0;">Создать/обновить рецепт</h3>
                <div class='recipe-line'>
                  <div id='previewFrom1' class='qmark'>A</div><span class='op'>+</span>
                  <div id='previewFrom2' class='qmark'>A</div><span class='op'>=</span>
                  <div id='previewTo' class='qmark'>B</div>
                </div>
                <form id="recipeForm" method="post">
                  <div class='grid'>
                    <div>
                      <label>Источник (A + A):</label><br>
                      <select name="fromMode" id="fromMode" style="width:100%;">
                        <option value="existing">Из существующего</option>
                        <option value="new">Создать новый</option>
                      </select>
                    </div>
                    <div>
                      <label>Результат (B):</label><br>
                      <select name="toMode" id="toMode" style="width:100%;">
                        <option value="existing">Из существующего</option>
                        <option value="new">Создать новый</option>
                      </select>
                    </div>
                    <div id="fromExistingFields"><label>Источник (существующий):</label><br><select name="from" id="fromSel">$options</select><div style="margin-top:8px;"><label>Название источника (рус.):</label><br><input name="fromName" id="fromName" style="width:100%;" /></div><div style="margin-top:8px;"><label>Награда источника:</label><br><input name="fromReward" type="number" value="10" style="width:100%;" /></div><div style="margin-top:8px;"><label>Фото источника:</label><br><input type="file" id="fromFile" accept="image/*" /> <button type="button" onclick="uploadFrom()">Загрузить</button><input name="fromPath" id="fromPath" style="width:100%;margin-top:6px;"/></div></div>
                    <div id="fromNewFields" style="display:none;"><label>Новый источник (название):</label><br><input name="fromNewName" style="width:100%;" /><div style="margin-top:8px;"><label>Награда нового источника:</label><br><input name="fromNewReward" type="number" value="10" style="width:100%;" /></div><div style="margin-top:8px;"><label>Фото нового источника:</label><br><input type="file" id="fromNewFile" accept="image/*" /> <button type="button" onclick="uploadFromNew()">Загрузить</button><input type="hidden" name="fromNewPath" id="fromNewPath" /></div></div>
                    <div id="toExistingFields"><label>Результат (существующий):</label><br><select name="to" id="toSel">$options</select><div style="margin-top:8px;"><label>Название результата (рус.):</label><br><input name="toName" id="toName" style="width:100%;" /></div><div style="margin-top:8px;"><label>Награда результата:</label><br><input name="toReward" type="number" value="10" style="width:100%;" /></div><div style="margin-top:8px;"><label>Фото результата:</label><br><input type="file" id="toFile" accept="image/*" /> <button type="button" onclick="uploadTo()">Загрузить</button><input name="toPath" id="toPath" style="width:100%;margin-top:6px;"/></div></div>
                    <div id="toNewFields" style="display:none;"><label>Новый результат (название):</label><br><input name="toNewName" style="width:100%;" /><div style="margin-top:8px;"><label>Награда нового результата:</label><br><input name="toNewReward" type="number" value="10" style="width:100%;" /></div><div style="margin-top:8px;"><label>Фото нового результата:</label><br><input type="file" id="toNewFile" accept="image/*" /> <button type="button" onclick="uploadToNew()">Загрузить</button><input type="hidden" name="toNewPath" id="toNewPath" /></div></div>
                  </div>
                  <button type="submit" style="margin-top:10px;">Сохранить рецепт</button>
                </form>
              </div>

              <h3>Текущие рецепты (с фото)</h3>
              $cards
        """.trimIndent()

        val generatorCards = generators.joinToString("") { g ->
            val p1 = ingredientMap[g.product1Id]?.nameRu ?: g.product1Id
            val p2 = ingredientMap[g.product2Id]?.nameRu ?: g.product2Id
            val p3 = ingredientMap[g.product3Id]?.nameRu ?: g.product3Id
            val image = imageOrPlaceholder(g.imagePath, g.nameRu)
            """
            <div class='card'>
              <div class='recipe-line'>$image <div><b>${esc(g.nameRu)}</b> (${esc(g.id)})</div></div>
              <div class='caption'>Уровень: L${g.level} | Лимит продуктов: ${g.maxProductsPerChargeCycle}</div>
              <div class='caption'>Родитель: ${esc(g.parentGeneratorId?.let { generatorsById[it]?.nameRu ?: it } ?: "нет")}</div>
              <div class='caption'>Продукты: ${esc(p1)}, ${esc(p2)}, ${esc(p3)}</div>
              <form method="post" style="margin-top:8px;">
                <input type="hidden" name="action" value="deleteGenerator" />
                <input type="hidden" name="generatorId" value="${esc(g.id)}" />
                <button type="submit" onclick="return confirm('Удалить генератор ${esc(g.nameRu)}?')">Удалить генератор</button>
              </form>
            </div>
            """.trimIndent()
        }.ifBlank { "<p>Пока нет генераторов.</p>" }

        val chainsSection = run {
            val children = generators.groupBy { it.parentGeneratorId }
            val roots = generators.filter { it.parentGeneratorId == null || generatorsById[it.parentGeneratorId] == null }
            val chains = roots.map { root ->
                val line = mutableListOf(root)
                var current = root
                val seen = mutableSetOf(current.id)
                while (true) {
                    val next = children[current.id].orEmpty().sortedBy { it.level }.firstOrNull { !seen.contains(it.id) } ?: break
                    line += next
                    seen += next.id
                    current = next
                }
                line
            }.filter { it.isNotEmpty() }
            if (chains.isEmpty()) "<p>Пока нет связей уровней.</p>" else chains.joinToString("") { chain ->
                val nodes = chain.joinToString(" <span class='op'>→</span> ") { g ->
                    "<span><b>${esc(g.nameRu)}</b> L${g.level} (${esc(g.id)})</span>"
                }
                "<div class='card'><div class='recipe-line'>$nodes</div></div>"
            }
        }

        val generatorsSection = """
              <div class='builder'>
                <h3 style="margin-top:0;">Создать генератор</h3>
                <form method="post">
                  <input type="hidden" name="action" value="createGenerator" />
                  <div class='grid'>
                    <div><label>Название генератора:</label><br><input name="generatorName" style="width:100%;" placeholder="например Генератор фруктов" /></div>
                    <div><label>Фото генератора:</label><br><input type="file" id="generatorFile" accept="image/*" /> <button type="button" onclick="uploadGenerator()">Загрузить</button><input type="hidden" name="generatorPath" id="generatorPath" /></div>
                    <div><label>Связать с уровнем:</label><br><select name="parentGeneratorId" style="width:100%;">$generatorParentOptions</select></div>
                    <div><label>Уровень (если без родителя):</label><br><input name="generatorLevel" type="number" min="1" value="1" style="width:100%;" /></div>
                    <div><label>Лимит продуктов:</label><br><input name="generatorMaxProducts" type="number" min="1" value="10" style="width:100%;" /></div>
                    <div><label>Продукт 1:</label><br><select name="product1" style="width:100%;">$options</select></div>
                    <div><label>Продукт 2:</label><br><select name="product2" style="width:100%;">$options</select></div>
                    <div><label>Продукт 3:</label><br><select name="product3" style="width:100%;">$options</select></div>
                  </div>
                  <button type="submit" style="margin-top:10px;">Создать генератор</button>
                </form>
              </div>

              <h3>Связи уровней генераторов</h3>
              $chainsSection

              <h3>Текущие генераторы</h3>
              $generatorCards
        """.trimIndent()

        return """
            <html><head><meta charset="UTF-8"><title>Merge Admin</title></head>
            <body style="font-family:Segoe UI;max-width:980px;margin:20px auto;background:#fff8ee;">
              <h2>Web админка</h2>
              <p style="color:#0b7a3b;">$message</p>
              <style>
                .imgbox{width:72px;height:72px;border:1px solid #d9b27b;border-radius:10px;display:flex;align-items:center;justify-content:center;background:#fff;overflow:hidden;}
                .imgbox img{max-width:64px;max-height:64px}
                .recipe-line{display:flex;align-items:center;gap:8px;font-weight:700}
                .op{font-size:20px;color:#7a4f2d}
                .qmark{width:72px;height:72px;border-radius:10px;border:2px dashed #c78d54;display:flex;align-items:center;justify-content:center;font-size:14px;color:#c78d54;text-align:center;padding:3px;}
                .card{background:#fff;border:1px solid #e6c89f;border-radius:12px;padding:10px;margin:8px 0}
                .caption{margin-top:6px;color:#6b4a2d;font-size:13px}
                .builder{background:#fff;border:1px solid #d8b78b;border-radius:12px;padding:14px;margin:12px 0}
                .grid{display:grid;grid-template-columns:1fr 1fr;gap:14px}
                .tabs{display:flex;gap:8px;margin:8px 0 14px 0}
                .nav{display:inline-block;padding:8px 12px;border-radius:9px;border:1px solid #d8b78b;background:#fff;color:#6b4a2d;text-decoration:none;font-weight:600}
                .nav.active{background:#f1d8b3}
              </style>

              <div class='tabs'>
                <a class='$ingredientsTabClass' href='/admin/ingredients'>Ингредиенты</a>
                <a class='$recipesTabClass' href='/admin/recipes'>Рецепты</a>
                <a class='$generatorsTabClass' href='/admin/generators'>Генераторы</a>
              </div>

              ${if (page == "recipes") recipesSection else if (page == "generators") generatorsSection else ingredientsSection}

              <script>
                const fromFile = document.getElementById('fromFile');
                const toFile = document.getElementById('toFile');
                const p1 = document.getElementById('previewFrom1');
                const p2 = document.getElementById('previewFrom2');
                const p3 = document.getElementById('previewTo');
                const generatorMap = $generatorLinksJson;

                function setPreview(target, file, fallback){
                  if(!file){ target.className='qmark'; target.textContent = fallback; return; }
                  const url = URL.createObjectURL(file);
                  target.className='imgbox';
                  target.innerHTML='<img src="'+url+'" />';
                }
                if (fromFile && toFile && p1 && p2 && p3) {
                  fromFile.addEventListener('change', ()=>{ setPreview(p1, fromFile.files[0], 'A'); setPreview(p2, fromFile.files[0], 'A'); });
                  toFile.addEventListener('change', ()=>{ setPreview(p3, toFile.files[0], 'B'); });
                }

                async function uploadInput(fileInputId, pathInputId){
                  const input = document.getElementById(fileInputId);
                  const file = input.files[0];
                  if(!file){ alert('Сначала выберите файл'); return; }
                  const dataUrl = await fileToDataUrl(file);
                  const body = new URLSearchParams();
                  body.set('fileName', file.name);
                  body.set('dataUrl', dataUrl);
                  const res = await fetch('/admin/upload', {method:'POST', headers:{'Content-Type':'application/x-www-form-urlencoded'}, body:body.toString()});
                  const text = await res.text();
                  if(!res.ok){ alert('Ошибка загрузки: '+text); return; }
                  document.getElementById(pathInputId).value = text;
                  alert('Загружено: '+text);
                }
                function uploadFrom(){ uploadInput('fromFile','fromPath'); }
                function uploadTo(){ uploadInput('toFile','toPath'); }
                function uploadFromNew(){ uploadInput('fromNewFile','fromNewPath'); }
                function uploadToNew(){ uploadInput('toNewFile','toNewPath'); }
                function uploadIngredient(){ uploadInput('ingredientFile','ingredientPath'); }
                function uploadGenerator(){ uploadInput('generatorFile','generatorPath'); }
                function fileToDataUrl(file){ return new Promise((resolve,reject)=>{ const r = new FileReader(); r.onload = ()=>resolve(r.result); r.onerror = reject; r.readAsDataURL(file); }); }

                async function ensureUploaded(fileId, pathId){
                  const fileEl = document.getElementById(fileId);
                  const pathEl = document.getElementById(pathId);
                  if (fileEl.files[0] && !pathEl.value.trim()) await uploadInput(fileId, pathId);
                }

                const recipeForm = document.getElementById('recipeForm');
                if (recipeForm) {
                  const fromMode = document.getElementById('fromMode');
                  const toMode = document.getElementById('toMode');
                  const fromExistingFields = document.getElementById('fromExistingFields');
                  const fromNewFields = document.getElementById('fromNewFields');
                  const toExistingFields = document.getElementById('toExistingFields');
                  const toNewFields = document.getElementById('toNewFields');

                  function syncModeFields(){
                    const fromIsNew = fromMode && fromMode.value === 'new';
                    const toIsNew = toMode && toMode.value === 'new';
                    if (fromExistingFields) fromExistingFields.style.display = fromIsNew ? 'none' : 'block';
                    if (fromNewFields) fromNewFields.style.display = fromIsNew ? 'block' : 'none';
                    if (toExistingFields) toExistingFields.style.display = toIsNew ? 'none' : 'block';
                    if (toNewFields) toNewFields.style.display = toIsNew ? 'block' : 'none';
                  }
                  if (fromMode) fromMode.addEventListener('change', syncModeFields);
                  if (toMode) toMode.addEventListener('change', syncModeFields);
                  syncModeFields();

                  recipeForm.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    try {
                      const fromIsNew = fromMode && fromMode.value === 'new';
                      const toIsNew = toMode && toMode.value === 'new';
                      if (fromIsNew) {
                        await ensureUploaded('fromNewFile','fromNewPath');
                      } else {
                        await ensureUploaded('fromFile','fromPath');
                      }
                      if (toIsNew) {
                        await ensureUploaded('toNewFile','toNewPath');
                      } else {
                        await ensureUploaded('toFile','toPath');
                      }
                      e.target.submit();
                    } catch (_) {
                      alert('Не удалось загрузить изображения перед сохранением.');
                    }
                  });
                }

                const generatorForms = Array.from(document.querySelectorAll("form")).filter(f => {
                  const actionInput = f.querySelector("input[name='action']");
                  return actionInput && actionInput.value === "createGenerator";
                });
                for (const form of generatorForms) {
                  const parentSel = form.querySelector("select[name='parentGeneratorId']");
                  const levelInput = form.querySelector("input[name='generatorLevel']");
                  const p1Sel = form.querySelector("select[name='product1']");
                  const p2Sel = form.querySelector("select[name='product2']");
                  const p3Sel = form.querySelector("select[name='product3']");

                  function syncGeneratorFromParent() {
                    const parentId = parentSel ? parentSel.value : "";
                    const parent = parentId ? generatorMap[parentId] : null;
                    const linked = !!parent;
                    if (linked) {
                      if (p1Sel) p1Sel.value = parent.p1 || "";
                      if (p2Sel) p2Sel.value = parent.p2 || "";
                      if (p3Sel) p3Sel.value = parent.p3 || "";
                      if (levelInput) levelInput.value = String((parent.level || 1) + 1);
                    }
                    if (p1Sel) p1Sel.disabled = linked;
                    if (p2Sel) p2Sel.disabled = linked;
                    if (p3Sel) p3Sel.disabled = linked;
                    if (levelInput) levelInput.readOnly = linked;
                  }

                  if (parentSel) {
                    parentSel.addEventListener('change', syncGeneratorFromParent);
                    syncGeneratorFromParent();
                  }

                  form.addEventListener('submit', async (e) => {
                    const fileEl = document.getElementById('generatorFile');
                    const pathEl = document.getElementById('generatorPath');
                    if (fileEl && pathEl && fileEl.files[0] && !pathEl.value.trim()) {
                      e.preventDefault();
                      try {
                        await uploadInput('generatorFile', 'generatorPath');
                        form.submit();
                      } catch (_) {
                        alert('Не удалось загрузить фото генератора');
                      }
                    }
                  });
                }

                const ingredientForm = document.getElementById('ingredientForm');
                if (ingredientForm) {
                  ingredientForm.addEventListener('submit', async (e) => {
                    e.preventDefault();
                    try {
                      await ensureUploaded('ingredientFile','ingredientPath');
                      e.target.submit();
                    } catch (_) {
                      alert('Не удалось загрузить изображение ингредиента.');
                    }
                  });
                }
              </script>
            </body></html>
        """.trimIndent()
    }

    private fun imageOrPlaceholder(path: String?, alt: String): String {
        return if (path.isNullOrBlank()) {
            "<div class='qmark'>${alt.take(10)}</div>"
        } else {
            val encoded = URLEncoder.encode(path, StandardCharsets.UTF_8).replace("+", "%20")
            "<div class='imgbox'><img src='/asset?path=$encoded' alt='${alt.replace("'", "&#39;")}'></div>"
        }
    }

    private fun parseForm(ex: HttpExchange): Map<String, String> {
        val body = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
        if (body.isBlank()) return emptyMap()
        return body.split("&").mapNotNull { pair ->
            val idx = pair.indexOf("=")
            if (idx <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
            val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            k to v
        }.toMap()
    }

    private fun generateIngredientId(name: String, existingIds: Set<String>): String {
        val base = name.trim()
            .uppercase()
            .replace(Regex("[^A-Z0-9]+"), "_")
            .trim('_')
            .ifBlank { "INGREDIENT" }

        if (!existingIds.contains(base)) return base
        var idx = 2
        while (existingIds.contains("${base}_$idx")) idx++
        return "${base}_$idx"
    }

    private fun generateGeneratorId(name: String, existingIds: Set<String>): String {
        val baseCore = name.trim()
            .uppercase()
            .replace(Regex("[^A-Z0-9]+"), "_")
            .trim('_')
            .ifBlank { "CUSTOM" }
        val base = "${GENERATOR_PREFIX}${baseCore}__"
        if (!existingIds.contains(base)) return base
        var idx = 2
        while (existingIds.contains("${base}_$idx")) idx++
        return "${base}_$idx"
    }

    private fun parseQuery(query: String?): Map<String, String> {
        if (query.isNullOrBlank()) return emptyMap()
        return query.split("&").mapNotNull { pair ->
            val idx = pair.indexOf("=")
            if (idx <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
            val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            k to v
        }.toMap()
    }

    private fun saveAssetFromDataUrl(fileName: String, dataUrl: String): String? {
        val marker = "base64,"
        val idx = dataUrl.indexOf(marker)
        if (idx == -1) return null
        val base64Part = dataUrl.substring(idx + marker.length)
        val bytes = runCatching { Base64.getDecoder().decode(base64Part) }.getOrNull() ?: return null
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outDir = File("src/assets")
        if (!outDir.exists()) outDir.mkdirs()
        val outFile = File(outDir, "${System.currentTimeMillis()}_$safeName")
        outFile.writeBytes(bytes)
        return outFile.absolutePath.replace("\\", "/")
    }

    private fun resolveImageFile(rawPath: String): File {
        val direct = File(rawPath)
        if (direct.exists()) return direct
        val userDir = File(System.getProperty("user.dir"))
        val byUserDir = File(userDir, rawPath)
        if (byUserDir.exists()) return byUserDir
        var cursor: File? = userDir
        repeat(6) {
            if (cursor == null) return@repeat
            val candidate = File(cursor, rawPath)
            if (candidate.exists()) return candidate
            cursor = cursor.parentFile
        }
        return direct
    }

    private fun sendHtml(ex: HttpExchange, html: String) {
        val bytes = html.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "text/html; charset=UTF-8")
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun detectContentType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            else -> "application/octet-stream"
        }
    }

    private fun isAuthorized(ex: HttpExchange): Boolean {
        val cookie = ex.requestHeaders.getFirst("Cookie") ?: return false
        return cookie.contains("admin_session=$ADMIN_SESSION")
    }

    private fun redirect(ex: HttpExchange, location: String) {
        ex.responseHeaders.set("Location", location)
        ex.sendResponseHeaders(302, -1)
    }
}
