# Infernal Kuudra Checker (Minecraft 26.2 Fabric)

## How to Build
1. Extract this zip folder into a clean directory.
2. Note: If you don't have a global `gradle` install, copy `gradlew`, `gradlew.bat`, and `gradle/wrapper/gradle-wrapper.jar` from your working Fabric project into this folder.
3. Open a terminal in this folder and run `gradlew.bat build` (or `gradle build`).
4. Grab `build/libs/infernal-checker-1.0.0.jar` and drop it into your `.minecraft/mods` folder alongside Fabric API for 26.2.

## Customizing the Mod Icon
Replace `src/main/resources/assets/infernal-checker/icon.png` with your own square `.png` image (e.g., 128x128 or 256x256) before running `build`.

## In-Game Commands
- `/inf <player>` - Check a player's Infernal Kuudra completions
- `/inf toggle` - Toggle automatic lookup when someone joins your party
- `/inf color <name|count|label> <code>` - Customize chat output colors
- `/inf key <apikey>` - Set your Hypixel API key
- `/inf help` - Print command list in chat
