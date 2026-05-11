import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPasswordField
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.JTextField

fun main() {
    SwingUtilities.invokeLater {
        val user = SessionStore.loadUser() ?: promptLogin() ?: return@invokeLater
        SessionStore.saveUser(user)

        val recipeStore = RecipeStoreFactory.create()
        WebAdminServer.start(recipeStore)

        val panel = MergeGamePanel(user, recipeStore)
        val frame = JFrame("Merge Kitchen: Фрукты и предметы")
        frame.defaultCloseOperation = JFrame.EXIT_ON_CLOSE
        frame.contentPane = panel
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                panel.saveProgress()
            }
        })
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isResizable = false
        frame.isVisible = true
    }
}

private fun promptLogin(): UserAccount? {
    while (true) {
        val usernameField = JTextField()
        val passwordField = JPasswordField()
        val panel = JPanel(null).apply {
            preferredSize = Dimension(280, 82)
            val userLabel = JLabel("Логин:")
            val passLabel = JLabel("Пароль:")
            userLabel.setBounds(8, 6, 80, 24)
            passLabel.setBounds(8, 44, 80, 24)
            usernameField.setBounds(86, 6, 180, 24)
            passwordField.setBounds(86, 44, 180, 24)
            add(userLabel)
            add(passLabel)
            add(usernameField)
            add(passwordField)
        }

        val result = JOptionPane.showConfirmDialog(
            null,
            panel,
            "Авторизация",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE
        )

        if (result != JOptionPane.OK_OPTION) return null

        val username = usernameField.text.trim()
        val password = String(passwordField.password)
        val user = AuthService.authenticate(username, password)
        if (user != null) return user

        JOptionPane.showMessageDialog(
            null,
            "Неверный логин или пароль",
            "Ошибка входа",
            JOptionPane.ERROR_MESSAGE
        )
    }
}
