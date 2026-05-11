import java.io.File

object AuthService {
    private val users = listOf(
        UserAccount(username = "admin", password = "Admin#2026", role = UserRole.ADMIN),
        UserAccount(username = "player", password = "Player#2026", role = UserRole.PLAYER)
    )

    fun authenticate(username: String, password: String): UserAccount? {
        return users.firstOrNull { it.username == username && it.password == password }
    }

    fun findByUsername(username: String): UserAccount? {
        return users.firstOrNull { it.username == username }
    }
}

object SessionStore {
    private val sessionFile = File("data/session.txt")

    fun loadUser(): UserAccount? {
        if (!sessionFile.exists()) return null
        val username = sessionFile.readText().trim()
        if (username.isBlank()) return null
        return AuthService.findByUsername(username)
    }

    fun saveUser(user: UserAccount) {
        if (!sessionFile.parentFile.exists()) sessionFile.parentFile.mkdirs()
        sessionFile.writeText(user.username)
    }
}

