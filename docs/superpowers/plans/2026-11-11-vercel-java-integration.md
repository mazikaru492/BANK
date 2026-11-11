# Vercel to Java integration

User requests completion, including deployment. Existing production project bank (prj_D5mAlFy9MREZ7U4u4M7qose3AUD7), team team_a6lcYzX2iAT1UN9fbnwcPb6n, domain bank-nu-eight.vercel.app. Java PC A is reachable only over local network at 172.22.80.175:8080. Preserve its data and all current edits; no migrations or account reset.

## Architecture

Browser same-origin /api/bank on Vercel -> HTTPS static ngrok domain -> authenticated loopback gateway on PC B -> Java on PC A. Business processing and JSON data remain on A. A and B must remain online; tunnel can move to A later when remote access exists. Existing authenticated ngrok installation supplies stable dev domain. No public direct Java port, no frontend secret.

## Steps

1. Test Vercel proxy and private gateway with mock servers: bounded JSON, origin validation, token validation, no redirect following, upstream errors, session cookie forwarding/Secure, timeout and no old DB fallback in Java mode.
2. Implement server-only proxy module, API Java dispatch, loopback token gateway. Local env stores a random 256-bit token; Vercel stores same token encrypted. Whitelist request/response headers; gateway rewrites Origin to Java's existing allowed localhost:8000 only after validating secret. API rejects non-HTTPS remote upstream.
3. Test local layers, start gateway and ngrok with restart scripts, verify unauthenticated tunnel is denied and authenticated session succeeds. Never log token/PIN/cookie.
4. Set project environment (Java mode, HTTPS backend URL, token), deploy exact whitelisted source files (no envs, login text, SQL, state, artifacts). Test production registration/logout/login/account isolation and remove own disposable account.
5. Independently review, fix findings, verify published endpoint and document startup/PC dependency, limits and remaining browser verification. Do not claim A deployment or database migration.
