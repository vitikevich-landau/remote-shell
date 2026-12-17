FROM alpine:3.22

# htop рисует экран, script создаёт псевдотерминал, а terminfo описывает управляющие последовательности.
RUN apk add --no-cache htop util-linux-misc ncurses-terminfo-base

# Тест договаривается об xterm и запускает приложение от непривилегированного пользователя.
ENV TERM=xterm-256color LINES=30 COLUMNS=100 HOME=/tmp
USER 65534:65534

# Псевдотерминал связывает ввод контейнера с клавишами htop и возвращает перерисовки в stdout.
ENTRYPOINT ["/usr/bin/script", "-qefc", "/usr/bin/htop", "/dev/null"]
