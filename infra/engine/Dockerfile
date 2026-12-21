# syntax=docker/dockerfile:1
#
# Open Integration Engine, for the walkthrough in docs/engine-walkthrough.md only.
#
# The project publishes no container image of 4.6 or later, and the last one (4.5.2) is for amd64 only. So this
# image is made from the project's own release, the platform-independent tarball, and its checksum from the release's
# sha256sums file:
# https://github.com/OpenIntegrationEngine/engine/releases/tag/v4.7.0
#
# The rest follows the runner stage of the project's own Dockerfile at that tag: the same Java base image, the same
# user and folders, and its configure-from-env script, which turns environment variables into conf/mirth.properties.
# https://github.com/OpenIntegrationEngine/engine/blob/v4.7.0/Dockerfile

FROM eclipse-temurin:21.0.9_10-jre-noble

ARG OIE_VERSION=4.7.0
ARG OIE_TARBALL=oie_unix_4_7_0.tar.gz
ARG OIE_SHA256=ab08558873dc6be1e474afaacc46efe94d29c945cd3381c10d0ae548ecb429de

ADD --checksum=sha256:${OIE_SHA256} \
    https://github.com/OpenIntegrationEngine/engine/releases/download/v${OIE_VERSION}/${OIE_TARBALL} /tmp/oie.tar.gz

# The base image has a user "ubuntu" (uid 1000). The project's image renames it to "engine", and so does this one.
RUN groupadd engine \
    && usermod -l engine ubuntu \
    && adduser engine engine \
    && mkdir -p /opt/engine \
    && tar -xzf /tmp/oie.tar.gz -C /opt/engine --strip-components=1 \
    && rm /tmp/oie.tar.gz \
    && mkdir -p /opt/engine/appdata /opt/engine/custom-extensions \
    && chown -R engine:engine /opt/engine

WORKDIR /opt/engine
VOLUME /opt/engine/appdata
EXPOSE 8443

USER engine
# The tarball has configure-from-env without the permission to run it, so bash runs it.
ENTRYPOINT ["bash", "./configure-from-env"]
CMD ["./oieserver"]
