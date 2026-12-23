# Clarity

Clarity is an open-source parser for Dota 2, CSGO, CS2 and Deadlock replay files, written in Java.

## Changelog
see the [Changelog](/CHANGELOG.md) for recent project activity.

# Replay Data

Clarity produces the following data you might be interested in from a replay. Choose from:

* **combat log**: a detailed log of events that happened in the game
* **entities**: in-game things like heroes, players, and creeps
* **modifiers**: auras and effects on in-game entities
* **temporary entities**: fire-and-forget things the game server tells the client about*
* **user messages**: many different things, including spectator clicks, global chat messages, overhead events (like last-hit gold, and much more), particle systems, etc.*
* **game events**: lower-level messages like Dota TV control (directed camera commands, for example), etc.*
* **voice data**: commentary in pro matches*
* **sounds**: sounds that occur in the game*
* **overview**: end-of-game summary, including players, game winner, match id, duration, and often picks/bans
* **unprocessed**: data is provided as original protobuf message object

# Requirements

* Java (21 and above)
* Gradle (for building)

# Usage

Depending on your project build, use one of the following.

Clarity comes with annotation processors. They check your listener methods at
compile time, and they generate code your project needs if it has its own
`@Provides` processors or its own events. Maven on JDK 23 or later and Gradle
don't run them unless you configure them as shown.

### Maven
```XML
<dependency>
	<groupId>com.skadistats</groupId>
	<artifactId>clarity</artifactId>
	<version>5.2.1</version>
</dependency>
```

```XML
<plugin>
	<groupId>org.apache.maven.plugins</groupId>
	<artifactId>maven-compiler-plugin</artifactId>
	<configuration>
		<annotationProcessorPaths>
			<path>
				<groupId>com.skadistats</groupId>
				<artifactId>clarity</artifactId>
				<version>5.2.1</version>
			</path>
		</annotationProcessorPaths>
	</configuration>
</plugin>
```

If you use other annotation processors, such as Lombok, list them there too:
Maven then only runs the ones in this list.

### Gradle (Groovy)
```
    implementation group: 'com.skadistats', name: 'clarity', version: '5.2.1'
    annotationProcessor group: 'com.skadistats', name: 'clarity', version: '5.2.1'
```

### Gradle (Kotlin)
```
    implementation("com.skadistats:clarity:5.2.1")
    annotationProcessor("com.skadistats:clarity:5.2.1")
```

# Example Code

For example code, please see the separate project [clarity-examples](https://github.com/skadistats/clarity-examples).

# License

See [LICENSE](/LICENSE) in the project root.
