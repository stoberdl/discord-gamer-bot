FROM eclipse-temurin:21-jdk

WORKDIR /app

RUN apt-get update && apt-get install -y maven curl git openssh-client tmux \
    libnss3 libatk-bridge2.0-0 libdrm2 libxkbcommon0 libgbm1 \
    libpango-1.0-0 libcairo2 libasound2t64 libxshmfence1 \
    libxcomposite1 libxdamage1 libxfixes3 libxrandr2 \
    fonts-noto-color-emoji \
    && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
    && apt-get install -y nodejs \
    && rm -rf /var/lib/apt/lists/*

RUN userdel -r ubuntu 2>/dev/null || true \
    && useradd -m -s /bin/bash -u 1000 botuser \
    && mkdir -p /app && chown -R botuser:botuser /app

ENV PUPPETEER_CACHE_DIR=/app/.puppeteer-cache

RUN npm install -g @anthropic-ai/claude-code ccusage
RUN npm install -g github:dandaka/ccquota

COPY scripts ./scripts
RUN cd scripts && npm install

COPY pom.xml .
RUN mvn dependency:go-offline -q

COPY src ./src

RUN mvn clean package
RUN cp target/gamer-bot-1.0-SNAPSHOT-jar-with-dependencies.jar app.jar

RUN chown -R botuser:botuser /app

USER botuser

CMD ["java", "-jar", "app.jar"]
