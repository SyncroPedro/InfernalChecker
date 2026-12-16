# Infernal Checker

A lightweight client-side Fabric mod for **Hypixel SkyBlock** (Minecraft 26.2) that displays players' **Infernal Kuudra** completion counts directly in Kuudra Party Finder tooltips, on party join, and via a manual lookup command.

---

## Features

* **Kuudra Party Finder Tooltips:** Hovering over any **Infernal Tier** listing in Party Finder displays each member's Infernal Kuudra run count directly next to their name (`PlayerName (60) [1,234 Runs]`). Lower-tier listings (Basic, Hot, Burning, Fiery) are ignored to avoid unnecessary API calls.
* **Automatic Party Join Lookups:** Automatically checks and prints the Infernal Kuudra completions of players who join your party via standard invites or Party Finder.
* **Manual Player Lookup (`/inf <player>`):** Quickly check any player's Infernal Kuudra completion count in chat, complete with lobby/party tab-autocomplete.
* **20-Minute Memory Cache & Lobby UUID Bypass:** Caches resolved UUIDs for the entire session (skipping Mojang API calls completely when the player is in your lobby/party) and caches run counts for **20 minutes** so repeat hovers or checks are instantaneous.
* **Rate-Limited API Requests:** Enforces a strict **2 requests/second** token-bucket rate limiter with a `100 ms` safety buffer to stay well within Hypixel Developer API limits.
* **Customizable Colors:** Customize the Minecraft color and formatting codes for player names, run counts, and labels in-game.

---

## Requirements

* **Minecraft:** `26.2`
* **Mod Loader:** [Fabric Loader](https://fabricmc.net) (`0.20.1+`)
* **Dependency:** [Fabric API](https://modrinth.com) (`0.161.0+26.2`)
* **Hypixel API Key:** A personal API key from the [Hypixel Developer Portal](https://developer.hypixel.net/dashboard)

---

## Installation

1. Download the latest `infernal-checker-x.x.x.jar` from the **Releases** page.
2. Place the `.jar` file into your `.minecraft/mods` folder alongside **Fabric API**.
3. Launch Minecraft and set your Hypixel API key in-game:
   ```text
   /inf key <your-api-key>
   ```
   *(Your key and settings are saved locally in `.minecraft/config/inf_checker.properties` and are never shared.)*

---

## Commands

| Command | Description |
| :--- | :--- |
| `/inf <player>` | Look up a player's Infernal Kuudra completion count |
| `/inf toggle` | Enable or disable automatic lookups when players join your party |
| `/inf color <name\|count\|label> <code>` | Customize output colors using Minecraft formatting codes (e.g., `b`, `6`, `a`) |
| `/inf key <apikey>` | Save your personal Hypixel API key |
| `/inf help` | Display the in-game command list |

---

## Building from Source

1. Clone the repository:
   ```bash
   git clone https://github.com/SyncroPedro/InfernalChecker.git
   cd InfernalChecker
   ```
2. Build the mod using Gradle (requires **Java 25**):
   ```bash
   ./gradlew build
   ```
3. Grab the compiled mod `.jar` (without `-sources`) from `build/libs/`.

---

## License

This project is licensed under the [MIT License](LICENSE).
