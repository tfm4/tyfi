FROM postgres:17-alpine
COPY entrypoint.sh /opt/finance-entrypoint.sh
COPY init-role.sh /docker-entrypoint-initdb.d/10-app-role.sh
RUN chmod 644 /opt/finance-entrypoint.sh /docker-entrypoint-initdb.d/10-app-role.sh
ENTRYPOINT ["sh","/opt/finance-entrypoint.sh"]
CMD ["postgres"]
