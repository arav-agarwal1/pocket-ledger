from fastapi import FastAPI

from core.config import get_settings
from core.errors import register_error_handlers
from core.limits import register_body_size_limit
from routers import account, bootstrap, config, events, health, otp, photos, session, sync

settings = get_settings()

app = FastAPI(title="Pocket Ledger API", version="0.1.0")

# Registered before the routers so nothing can leave without the §3.1 envelope.
register_error_handlers(app)

# In front of routing and parsing both: every bound in `schemas/` runs on a body that has
# already been received, and the cost of receiving it is the thing this refuses.
register_body_size_limit(app)

# Everything is versioned under /v1 and old clients keep working — assume a permanent long
# tail of old app versions (docs/CONVENTIONS.md).
for router in (
    health.router,
    config.router,
    bootstrap.router,
    session.router,
    sync.router,
    otp.router,
    account.router,
    photos.router,
    events.router,
):
    app.include_router(router, prefix=settings.api_prefix)
