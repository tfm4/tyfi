FROM postgres:17-alpine
RUN apk add --no-cache python3 py3-cryptography
WORKDIR /opt/backup
COPY backup.py test_backup.py ./
ENTRYPOINT ["python3", "/opt/backup/backup.py"]
CMD ["loop"]
