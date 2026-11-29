# Pin to the exact upstream release currently deployed (avoid :latest drift).
# Rebase header.php and index.php intentionally when upgrading Wallos.
FROM bellamy/wallos@sha256:0006879778f31a962a3873f7682514b92a3c7665dcbc4764fcc241ad968eaccd

COPY calendar.php /var/www/html/calendar.php
COPY calendar-feed.php calendar-feed-token.php calendar-feed.js /var/www/html/
COPY open-margin-wallos-sync.php /var/www/html/open-margin-wallos-sync.php
COPY install-wallos-sync.php /tmp/install-wallos-sync.php
RUN php /tmp/install-wallos-sync.php && rm -f /tmp/install-wallos-sync.php && \
    sh -n /var/www/html/startup.sh && \
    php -l /var/www/html/api/subscriptions/set_subscriptions.php && \
    php -l /var/www/html/api/subscriptions/get_subscriptions.php && \
    php -l /var/www/html/api/subscriptions/get_ical_feed.php
COPY about.php /var/www/html/about.php
COPY stats.php /var/www/html/stats.php
COPY finance-unified-common.php /var/www/html/finance-unified-common.php
COPY finance-unified-data.php /var/www/html/finance-unified-data.php
COPY finance-unified-action.php /var/www/html/finance-unified-action.php
COPY finance-unified.js /var/www/html/finance-unified.js
COPY finance-unified.css /var/www/html/finance-unified.css
COPY dashboard-refresh.css /var/www/html/dashboard-refresh.css
COPY dashboard-carousel.js /var/www/html/dashboard-carousel.js
COPY ui-unified.css /var/www/html/ui-unified.css
COPY ui-unified.js /var/www/html/ui-unified.js
COPY expenses.php /var/www/html/expenses.php
COPY daily-spend-chart-v2.js /var/www/html/daily-spend-chart-v2.js
COPY expenses-action.php /var/www/html/expenses-action.php
COPY expenses-export.php /var/www/html/expenses-export.php
COPY pairing.php /var/www/html/pairing.php
COPY pairing-action.php /var/www/html/pairing-action.php
COPY pairing-qrcode.min.js /var/www/html/pairing-qrcode.min.js
COPY ledger-common.php /var/www/html/ledger-common.php
COPY header.php /var/www/html/includes/header.php
COPY manifest.php /var/www/html/manifest.php
COPY mobile-menu-expenses.php /var/www/html/images/siteicons/svg/mobile-menu/expenses.php
COPY index.php /var/www/html/index.php
COPY service-worker.php /var/www/html/service-worker.php

# Nginx static-file worker is "nginx", not the PHP-FPM "www-data" user.
# Normalize public CSS/JS after COPY. Do not widen permissions on secrets.
RUN chmod 0644 /var/www/html/finance-unified.css \
               /var/www/html/finance-unified.js \
               /var/www/html/daily-spend-chart-v2.js \
               /var/www/html/dashboard-refresh.css \
               /var/www/html/dashboard-carousel.js \
               /var/www/html/ui-unified.css \
               /var/www/html/ui-unified.js \
               /var/www/html/calendar-feed.js \
               /var/www/html/pairing-qrcode.min.js

LABEL org.opencontainers.image.title="Open Margin (清衡) · Wallos-powered finance" \
      org.opencontainers.image.description="Wallos vendor UI with custom expense ledger endpoint. Two separate databases."

# The retired subscription/payment reconciliation page must stay unavailable.
RUN rm -f /var/www/html/integration.php && \
    sed -i '/location ~ \\.db\$ {/i\        location = /db { return 404; }\n        location ^~ /db/ { return 404; }\n        location = /api/subscriptions/get_ical_feed.php { return 404; }' \
        /etc/nginx/nginx.conf /etc/nginx/http.d/default.conf && \
    sed -i '/location = \/api\/subscriptions\/get_ical_feed.php/i\        location = /calendar-feed.php {\n            access_log off;\n            error_log /var/log/nginx/error.log crit;\n            fastcgi_pass 127.0.0.1:9000;\n            fastcgi_param SCRIPT_FILENAME /var/www/html/calendar-feed.php;\n            include fastcgi_params;\n        }' /etc/nginx/nginx.conf && \
    sed -i '/location = \/api\/subscriptions\/get_ical_feed.php/i\        location = /calendar-feed.php {\n            access_log off;\n            error_log /var/log/nginx/error.log crit;\n            fastcgi_pass unix:/var/run/php-fpm.sock;\n            fastcgi_param SCRIPT_FILENAME /var/www/html/calendar-feed.php;\n            include fastcgi_params;\n        }' /etc/nginx/http.d/default.conf && \
    sed -i 's/"\$request"/"\$request_method \$uri \$server_protocol"/; s/"\$http_referer" /"-" /' /etc/nginx/nginx.conf && \
    grep -Fq 'location ^~ /db/' /etc/nginx/nginx.conf && \
    grep -Fq 'location ^~ /db/' /etc/nginx/http.d/default.conf && \
    printf '%s\n' 'display_errors=Off' 'log_errors=On' > /usr/local/etc/php/conf.d/open-margin-errors.ini

ARG OPENMARGIN_RELEASE_REVISION=source
LABEL org.opencontainers.image.revision=$OPENMARGIN_RELEASE_REVISION
