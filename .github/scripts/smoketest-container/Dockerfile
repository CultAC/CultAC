FROM eclipse-temurin:25-jdk-noble

# Ubuntu mirrors answer 404 or "Mirror sync in progress?" mid-sync: retry each fetch, and on failure start over
# from fresh package lists, since a stale index names pool files the mirror no longer has.
RUN printf 'Acquire::Retries "5";\nAcquire::http::Timeout "60";\n' > /etc/apt/apt.conf.d/80-ci-retries \
    && for attempt in 1 2 3 4; do \
        rm -rf /var/lib/apt/lists/* \
        && apt-get update \
        && apt-get install -y --no-install-recommends \
            ca-certificates curl git python3 unzip xvfb xauth x11-utils fonts-dejavu-core \
            libgl1-mesa-dri libglx-mesa0 libxrender1 libxtst6 libxi6 libxrandr2 \
            libxcursor1 libxinerama1 libasound2t64 libgtk-3-0t64 \
        && break; \
        if [ "$attempt" -eq 4 ]; then exit 1; fi; \
        echo "apt attempt $attempt failed; retrying with fresh package lists" >&2; \
        sleep $((attempt * 30)); \
    done \
    && rm -rf /var/lib/apt/lists/*
