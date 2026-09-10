# DEVELOPMENT.md

Build, run, environment, and workflow notes for the Gamer-Bot Discord bot. For repo
architecture and system design, see ARCHITECTURE.md.

## Development Commands

### Build and Package
```bash
mvn clean compile          # Compile source code
mvn clean package          # Build JAR with dependencies
```

### Testing
```bash
mvn test                   # Run unit tests
```

### Running the Bot
```bash
# Build and run locally
mvn clean package
java -jar target/gamer-bot-1.0-SNAPSHOT-jar-with-dependencies.jar

# With Docker Compose
docker-compose up -d
```

### Testing AI Chat
The AI chat feature (`@R <message>`) requires the `claude` CLI to be available in the runtime environment. For testing, build and run via the Docker image since the CLI must be installed in the container. Local `java -jar` will only work if `claude` is installed and authenticated on the host machine.

## Environment Configuration

Required environment variables (stored in `.env`):
```bash
DISCORD_BOT_TOKEN=your_discord_bot_token
SUPABASE_URL=your_supabase_project_url
SUPABASE_KEY=your_supabase_anon_key
```

### Chat invocation prefixes
`r <text>` chats with normal model picking; `rh` forces haiku, `ro` opus, `rs` sonnet. `re` (exact)
stops every claude the bot is running, and `ree` still rebuilds/restarts - both limited to the
opus guild or full-tools users. Ready-check forms (`r`, `r in 10`, `r at 9`) keep their meaning.

## Standard Workflow
1. First think through the problem, read the codebase for relevant files, and write a plan to todo.md.
2. The plan should have a list of todo items that you can check off as you complete them
3. Before you begin working, check in with me and I will verify the plan.
4. Then, begin working on the todo items, marking them as complete as you go.
5. Please every step of the way just give me a high level explanation of what changes you made
6. Make every task and code change you do as simple as possible. We want to avoid making any massive or complex changes. Every change should impact as little code as possible. Everything is about simplicity.
7. Finally, add a review section to the todo.md file with a summary of the changes you made and any other relevant information.
