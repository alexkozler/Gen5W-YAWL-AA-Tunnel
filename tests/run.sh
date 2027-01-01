#!/bin/bash
# The service, the network script and the phone's relay against each other, in containers: tests/run.sh [scene ...]
# Scenes: traffic, life, silence, turns, sharing (car.py); all of them, at the same time, without a name. Takes about a minute.
# Needs Docker with /dev/net/tun. IMAGE: another image with gcc, mksh, JDK 21 and Python 3, instead of tests/Dockerfile.
set -e
cd "$(dirname "$0")/.."
SRC=$(pwd -W 2>/dev/null || pwd)
RUN=aatunnel-test-$$
export MSYS_NO_PATHCONV=1
[ -n "$IMAGE" ] || { IMAGE=aatunnel-test; docker build -q -t $IMAGE tests > /dev/null; }
SCENES=${*:-traffic life silence turns sharing}
end() {
    docker ps -aq --filter "label=run=$RUN" | xargs -r docker rm -f > /dev/null
    docker network rm $RUN-wifi $RUN-net > /dev/null 2>&1 || true
    docker volume rm $RUN > /dev/null 2>&1 || true
}
trap end EXIT
docker volume create $RUN > /dev/null
docker network create --internal --subnet 172.31.77.0/24 $RUN-wifi > /dev/null
docker network create --internal --subnet 203.0.113.0/24 $RUN-net > /dev/null
docker run --rm --label run=$RUN -v "$SRC:/src:ro" -v $RUN:/built "$IMAGE" sh -ec '
gcc -O2 -Wall -Wextra -Werror -Wno-format-truncation -o /built/service /src/native/internet.c &
mkdir /built/classes
javac -nowarn -Xlint:-options -d /built/classes /src/tests/Phone.java /src/phone/src/com/genymobile/gnirehtet/relay/*.java \
    /src/common/src/com/yawl/aatunnel/Protocol.java /src/common/src/com/yawl/aatunnel/Routes.java 2>&1 | grep -v "^Note:" || true
wait $!'
start() { docker run -d --label run=$RUN -v "$SRC:/src:ro" -v $RUN:/built:ro "$@" > /dev/null; }
start --name $RUN-internet --network $RUN-net --ip 203.0.113.10 "$IMAGE" python3 -u /src/tests/internet.py
start --name $RUN-mute --network $RUN-wifi --ip 172.31.77.4 "$IMAGE" python3 -u /src/tests/mute.py
start --name $RUN-phone --network $RUN-wifi --ip 172.31.77.3 "$IMAGE" sh -c \
    'until ls -d /sys/class/net/eth1; do sleep 0.1; done > /dev/null 2>&1; exec java -cp /built/classes Phone'
docker network connect --ip 203.0.113.3 $RUN-net $RUN-phone
for box in internet phone; do
    for i in $(seq 100); do docker logs $RUN-$box 2>&1 | grep -q ready && break; sleep 0.1; done
done
result=0 n=20
for scene in $SCENES; do
    n=$((n + 1))
    docker run --rm --label run=$RUN --network $RUN-wifi --ip 172.31.77.$n --cap-add NET_ADMIN --device /dev/net/tun \
        -v "$SRC:/src:ro" -v $RUN:/built:ro "$IMAGE" python3 /src/tests/car.py $scene 172.31.77.3 172.31.77.4 > "${TMPDIR:-/tmp}/$RUN-$scene" 2>&1 &
    eval "job_$scene=$!"
done
for scene in $SCENES; do
    eval "wait \$job_$scene" || result=1
    echo "== $scene"
    cat "${TMPDIR:-/tmp}/$RUN-$scene"
done
[ $result = 0 ] || { echo "== the phone"; docker logs $RUN-phone 2>&1 | tail -40; }
[ $result = 0 ] && echo "All passed." || echo "FAILED."
exit $result
