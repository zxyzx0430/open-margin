FROM python:3.11-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY backend/requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -r requirements.txt && \
    mkdir -p /data/finance && chown -R www-data:www-data /data/finance
COPY backend/app.py backend/app_csv_export.py backend/backup_snapshot.py backend/catalog_migration.py backend/catalog_sync.py backend/config.py backend/device_status.py backend/features.py backend/import_operations.py backend/integration.py \
     backend/ledger_catalog.py backend/ledger_export.py backend/mcp_access.py backend/mcp_audit.py backend/mcp_batch.py backend/mcp_batch_schemas.py backend/mcp_contract.py backend/mcp_service.py \
     backend/mcp_stdio.py backend/oauth_support.py backend/request_limits.py backend/review_status.py backend/subscription_sync.py backend/sync_v2.py \
     backend/transaction_import.py backend/transaction_query.py backend/v15_reconciliation.py backend/wallos_api.py \
     backend/wallos_bridge.py backend/wallos_ledger.py backend/web_login.py backend/webdav_client.py backend/xlsx_reader.py \
     backend/catalog_common.py backend/catalog_schema.py backend/ledger_categories.py backend/ledger_tags.py \
     backend/mcp_catalog.py backend/mcp_files.py backend/mcp_runtime.py backend/mcp_subscriptions.py \
     backend/undo_operations.py \
     backend/connections.html backend/connections.js backend/dashboard.html /app/
USER 33:33
EXPOSE 8767
ARG OPENMARGIN_RELEASE_REVISION=source
LABEL org.opencontainers.image.revision=$OPENMARGIN_RELEASE_REVISION
CMD ["uvicorn","app:app","--host","0.0.0.0","--port","8767","--workers","1","--no-access-log"]
