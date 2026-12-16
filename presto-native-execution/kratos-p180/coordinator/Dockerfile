ARG BASE_IMAGE
FROM ${BASE_IMAGE}
LABEL org.opencontainers.image.version="final-20261214-p180" org.opencontainers.image.base.digest="sha256:44d3745f8736bcd98fe90a249bb82f4f7c8333c636737527779ef06492fb4f3d" com.nvidia.presto.profile="qb18final"
ENV AWS_DEFAULT_REGION="us-east-2"
ENV AWS_REGION="us-east-2"
COPY defaults/ /opt/presto-p180/
RUN mv /opt/presto-server/etc /opt/presto-p180/upstream-etc
RUN mkdir -p /opt/presto-server && cp -a /opt/presto-p180/etc /opt/presto-server/etc && touch /opt/presto-server/etc/.p180-defaults && chmod -R a+rX /opt/presto-p180 /opt/presto-server/etc
ENTRYPOINT []
CMD ["/usr/bin/python3","/opt/presto-p180/start.py"]
