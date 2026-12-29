package dev.sifi11.ditherlauncher.apps

/** The AI apps the launcher knows. What was checked about each is in docs/ai-apps.md. */
object AiCatalog {
    private const val T3_PORT = 3773

    val all = listOf(
        AiApp(
            id = "t3code",
            name = "T3 Code",
            vendor = "T3 Tools",
            summary = "One place to run the coding agents you've installed and signed in to.",
            homepage = "https://t3.codes",
            bin = "t3",
            command = listOf("t3", "serve", "--port", "$T3_PORT"),
            install = "curl -fsSL https://t3.codes/install.sh | sh",
            update = "t3 update --yes",
            // Projects and threads stay, as an agent's settings and sign-in do.
            uninstall = "t3 uninstall --yes",
            downloadMb = 160,
            phonePackage = "com.t3tools.t3code",
            phoneNote = "It's made for a phone's screen and tells you when an agent needs you. It's a remote control, though: " +
                "it needs T3 Code running on a computer, or here in Ubuntu. To use it with this phone's agents, get both.",
            port = T3_PORT,
            pair = listOf("t3", "pair", "--label", "Dither Launcher"),
            phoneHelp = "https://github.com/pingdotgg/t3code/blob/main/docs/user/remote-access.md",
        ),
        AiApp(
            id = "hermes",
            name = "Hermes",
            vendor = "Nous Research",
            summary = "An agent that remembers, learns skills as it works and runs on a schedule.",
            homepage = "https://hermesagent.com",
            bin = "hermes",
            command = listOf("hermes"),
            // Under proot its Chromium has no sandbox, there is no desktop to control and nothing to run a service.
            install = "curl -fsSL https://hermesagent.com/install.sh | bash -s -- --skip-setup --skip-browser --skip-computer-use --no-gateway-service",
            update = "hermes update",
            // Its uninstaller keeps settings, memory and chats, but also gigabytes of tools it would download again.
            uninstall = "hermes uninstall --yes\nrm -rf ~/.hermes/installs ~/.hermes/tools ~/.hermes/cache ~/.hermes/runtime",
            downloadMb = 800,
            phonePackage = "ai.nousresearch.hermes.mobile",
            phoneNote = "It's made for a phone's screen and needs nothing installed here. It runs on Hermes Cloud, which asks you to pick a plan, " +
                "or connects to a Hermes you run yourself.",
            phoneHelp = "https://hermesagent.com/docs/user-guide/mobile",
        ),
    )
}
