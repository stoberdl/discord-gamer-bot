FROM eclipse-temurin:21-jdk

WORKDIR /app

RUN apt-get update && apt-get install -y maven curl git openssh-client \
    libnss3 libatk-bridge2.0-0 libdrm2 libxkbcommon0 libgbm1 \
    libpango-1.0-0 libcairo2 libasound2t64 libxshmfence1 \
    libxcomposite1 libxdamage1 libxfixes3 libxrandr2 \
    fonts-noto-color-emoji \
    && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
    && apt-get install -y nodejs \
    && rm -rf /var/lib/apt/lists/*

RUN useradd -m -s /bin/bash -u 1001 botuser \
    && mkdir -p /app && chown -R botuser:botuser /app

RUN npm install -g @anthropic-ai/claude-code ccusage

COPY scripts ./scripts
RUN cd scripts && npm install

COPY pom.xml .
RUN mvn dependency:go-offline -q

COPY src ./src
COPY normal.png .
COPY scary.jpg .

RUN mvn clean package -DskipTests
RUN cp target/gamer-bot-1.0-SNAPSHOT-jar-with-dependencies.jar app.jar

RUN java -cp app.jar com.microsoft.playwright.CLI install chromium || true

RUN chown -R botuser:botuser /app

USER botuser

CMD ["java", "-jar", "app.jar"]
