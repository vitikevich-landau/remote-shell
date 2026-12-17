# Установка и запуск на Windows и Linux

[К руководству](README.md) · [Архитектура](architecture.md) · [Протокол](protocol.md) · [Консоль и тесты](console-and-tests.md)

Инструкция покрывает сборку из исходников, запуск готовых JAR и проверку связи. На стенде Relay работает на Linux, а Client и Agent могут работать на Windows или Linux.

Рабочий Agent этого проекта **отклоняет любой запрос**. По этой причине проверка после установки заканчивается сообщением «Произвольные команды запрещены» и кодом `2` у Client. В тестах подключается отдельный обработчик, который проверяет потоковый вывод и ввод.

## 1. Подготовьте Java

Для сборки и запуска всех ролей используйте **JDK 21**. Он нужен также для генерации Javadoc. Client и Common компилируются с уровнем Java 17, Relay, Agent и Integration — с уровнем Java 21. Выбор JDK 21 для всего стенда упрощает проверку версий.

### Windows

Скачайте [Eclipse Temurin JDK 21](https://adoptium.net/temurin/releases/?version=21) для своей архитектуры и установите его по [инструкции Adoptium](https://adoptium.net/installation). Или укажите путь к уже установленному JDK в текущем PowerShell. Замените путь в примере на фактическую папку с подкаталогом `bin`.

```powershell
$env:JAVA_HOME = 'C:\Tools\jdk-21'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
java -version
javac -version
```

### Linux

Установите JDK 21 для своей архитектуры из репозитория дистрибутива или выберите пакет либо архив из [выпусков Eclipse Temurin 21](https://adoptium.net/temurin/releases/?version=21). Для пакетов Debian, RPM и Alpine сверяйтесь с [инструкцией Adoptium для Linux](https://adoptium.net/installation/linux/).

Если JDK уже доступен в терминале, проверьте версии. Если установлено несколько JDK, подставьте фактический путь к Java 21. В примере указан каталог, выбранный при распаковке.

```bash
export JAVA_HOME="$HOME/.local/jdks/jdk-21"
export PATH="$JAVA_HOME/bin:$PATH"
java -version
javac -version
```

## 2. Соберите проект один раз

Откройте корень проекта, где находятся `pom.xml`, `mvnw.cmd` и `mvnw`. Проект использует [Maven Wrapper](https://maven.apache.org/tools/wrapper/) версии **3.3.4**. В [его настройках](../../.mvn/wrapper/maven-wrapper.properties) указано, что он скачивает Maven **3.9.11**. Для первой сборки нужны доступ к Maven Central и установленные JDK 21 и Javadoc.

**PowerShell на Windows**

```powershell
.\mvnw.cmd -version
.\mvnw.cmd verify
```

**Терминал на Linux**

```bash
./mvnw -version
./mvnw verify
```

Если после распаковки архива у `mvnw` пропал бит исполнения, используйте `sh ./mvnw verify`. По завершении сборки дождитесь `BUILD SUCCESS`. В OpenIDE тот же корневой проект можно собрать кнопкой запуска конфигурации **Build (Maven verify)** с JDK 21.

| Роль | Готовый JAR | Куда копировать |
| --- | --- | --- |
| Client | `client/target/client-1.0-SNAPSHOT.jar` | Windows или Linux, где вводят запросы |
| Relay | `relay/target/relay-1.0-SNAPSHOT.jar` | Linux-машина Relay |
| Agent | `agent/target/agent-1.0-SNAPSHOT.jar` | Windows или Linux, где запущен обработчик |

Используйте обычные JAR из таблицы. В них уже упакованы классы `common`, а файлы с префиксом `original-` относятся к промежуточному этапу упаковки. Устанавливать Maven на каждую машину стенда не требуется. На машинах, где только запускаются JAR, нужен Java 21.

## 3. Определите адреса и порты

Пример разделённого стенда использует условные имена `relay.lab.example` и `agent.lab.example`. Замените их на IP-адреса или DNS-имена ваших лабораторных машин.

| Кто открывает TCP-соединение | Куда | Пример порта |
| --- | --- | --- |
| Client на Windows или Linux | Relay на Linux | `9000` |
| Relay на Linux | Agent на Windows или Linux | `9001` |

Client подключается только к Relay. Relay обращается к одному Agent по адресу из своего `config.properties`. Входящий порт Relay должен быть доступен лабораторным клиентам, а входящий порт Agent — машине Relay. Прямой входящий доступ к Client для этой схемы не требуется.

Размещайте эти роли в доверенной изолированной сети. Код открывает обычные TCP-сокеты, без TLS. Relay проверяет клиента по общему секрету, а Agent отдельно не проверяет Relay. Оставляйте лабораторные порты закрытыми для внешней сети. О границе между двумя соединениями см. [Протокол](protocol.md).

**Если все три процесса находятся на одном Linux-хосте**, укажите `127.0.0.1` и для адреса Relay в Client, и для адреса Agent в Relay. В двух разных машинах или сетевых пространствах `127.0.0.1` всегда указывает на ту среду, где запущен вызывающий процесс. Для Windows-клиента и Relay в отдельной Linux-VM нужен доступный клиенту адрес этой VM. Эти параметры задают адрес назначения. Relay и Agent сами создают слушающие сокеты без явной привязки к loopback, поэтому входящий доступ ограничивается изоляцией стенда и правилами сети.

## 4. Создайте рабочую папку и конфигурацию каждой роли

У каждой роли есть свой экземпляр `config.properties`. Программа ищет его **в текущей рабочей папке**, поэтому проще положить JAR рядом с этим файлом и перейти в папку перед запуском. Рабочие папки удобнее держать вне репозитория, чтобы файлы с секретами не попали в коммит.

Пример размещения, где `~` означает домашний каталог текущего пользователя.

| Роль | Рабочая папка | Что в ней лежит |
| --- | --- | --- |
| Client | `~/remote-shell-lab/client` | `client-1.0-SNAPSHOT.jar`, `config.properties` |
| Relay | `~/remote-shell-lab/relay` | `relay-1.0-SNAPSHOT.jar`, `config.properties` |
| Agent | `~/remote-shell-lab/agent` | `agent-1.0-SNAPSHOT.jar`, `config.properties` |

Убедитесь, что имя именно `config.properties`. Windows может скрывать расширения и сохранить `config.properties.txt`. Сохраните параметры в виде обычных строк `ключ=значение` и используйте ASCII для значений из этой инструкции, чтобы файл одинаково читался на всех машинах.

### Agent на Windows или Linux

```properties
agent.port=9001
```

`agent.port` задаёт порт прослушивания. Это же число нужно указать в конфигурации Relay.

### Relay на Linux

```properties
relay.admin.port=9000
relay.agent.host=agent.lab.example
agent.port=9001
auth.secret=REPLACE_WITH_LAB_SECRET
```

`relay.admin.port` задаёт порт для Client. Часть с `relay.agent.host` и `agent.port` задаёт адрес Agent, к которому Relay подключается после проверки клиента.

### Client на Windows или Linux

```properties
admin.relay.host=relay.lab.example
admin.relay.port=9000
auth.secret=REPLACE_WITH_LAB_SECRET
```

Замените `REPLACE_WITH_LAB_SECRET` одной и той же сгенерированной строкой в Client и Relay. В конфиге Agent этого секрета нет. Ограничьте доступ к файлам с секретом на уровне учётной записи, под которой запускается процесс. На Linux с обычной локальной файловой системой под владельцем файла это можно сделать командой `chmod 600 config.properties`.

### Два агента одновременно

Один процесс Relay направляет клиентов по одному адресу агента. Чтобы подключаться к агентам на двух машинах одновременно, запустите на Linux два экземпляра Relay с отдельными `config.properties` и рабочими папками. Одни и те же JAR можно скопировать в обе папки.

| Экземпляр | Папка на Linux | Входящий порт Relay | Адрес назначения в конфиге Relay |
| --- | --- | --- | --- |
| Relay для Windows-агента | `~/remote-shell-lab/relay-windows` | `9000` | `agent-win.lab.example:9001` |
| Relay для Linux-агента | `~/remote-shell-lab/relay-linux` | `9002` | `agent-linux.lab.example:9001` |

В конфигурации клиента укажите адрес Linux-машины Relay и нужный входящий порт в `admin.relay.port`. Секрет должен совпадать с секретом выбранного экземпляра Relay. Порт агента может совпадать на двух разных машинах.

## 5. Запустите Agent, затем Relay, затем Client

Каждую роль запускайте на своей машине или в отдельном терминале. Команды ниже предполагают, что `java -version` в этом терминале уже показывает версию 21.

### Agent

**Windows**

```powershell
Set-Location "$HOME\remote-shell-lab\agent"
java -jar .\agent-1.0-SNAPSHOT.jar
```

**Linux**

```bash
cd "$HOME/remote-shell-lab/agent"
java -jar ./agent-1.0-SNAPSHOT.jar
```

Дождитесь сообщения `Учебный Agent запущен`.

### Relay на Linux

```bash
cd "$HOME/remote-shell-lab/relay"
java -jar ./relay-1.0-SNAPSHOT.jar
```

Дождитесь сообщения `RelayServer запущен`. Само соединение с Agent откроется после того, как Client подключится к Relay и пройдёт проверку секрета.

### Client

**Windows**

```powershell
Set-Location "$HOME\remote-shell-lab\client"
java -jar .\client-1.0-SNAPSHOT.jar
```

**Linux**

```bash
cd "$HOME/remote-shell-lab/client"
java -jar ./client-1.0-SNAPSHOT.jar
```

После приглашения `>` введите `status` и нажмите Enter. Ожидается «Произвольные команды запрещены» в потоке ошибок. Завершите Client командой `exit`. Для остановки Relay и Agent нажмите **Ctrl+C** в окнах, где они запущены.

**В `cmd.exe`** проверьте, что `java -version` показывает версию 21, и выполните команды каждой роли в отдельном окне.

```bat
cd /d "%USERPROFILE%\remote-shell-lab\agent"
java -jar agent-1.0-SNAPSHOT.jar
```

```bat
cd /d "%USERPROFILE%\remote-shell-lab\client"
java -jar client-1.0-SNAPSHOT.jar
```

Для сборки в `cmd.exe` вызовите `mvnw.cmd verify` из корня проекта. Для ввода клавиш без Enter см. [режимы консоли](console-and-tests.md#ввод-без-enter-на-windows-и-linux).

## 6. Проверьте разделение вывода и ошибок

Для проверки одним запросом используйте режим `--interactive`. Он отправляет указанный запрос сразу, поэтому Enter для отправки `status` здесь не нужен. Запустите Agent и Relay как в предыдущем шаге.

**В папке Client на Windows**

```powershell
java -jar .\client-1.0-SNAPSHOT.jar --interactive status 1>stdout.log 2>stderr.log
$LASTEXITCODE
Get-Content .\stderr.log
```

**В папке Client на Linux**

```bash
java -jar ./client-1.0-SNAPSHOT.jar --interactive status >stdout.log 2>stderr.log
printf 'Код выхода %s\n' "$?"
cat stderr.log
```

Ожидается пустой `stdout.log`, сообщение об отказе в `stderr.log` и код выхода Client `2`. Отказ подтверждает, что запрос дошёл до Agent, а Client получил ответ. Если соединение оборвалось раньше, в `stderr.log` будет диагностическое сообщение клиента, а код выхода может отличаться.

При проверке руководства этот результат получили клиенты на Windows и Linux при подключении к Linux-реле и Linux-агенту в локальном Docker-стенде.

## 7. Запустите тест с `htop` при необходимости

Docker нужен только для дополнительного интеграционного сценария. Для Windows используйте [Docker Desktop с Linux-контейнерами](https://docs.docker.com/desktop/setup/install/windows-install/), для Linux — [Docker Engine](https://docs.docker.com/engine/install/). Проверьте `docker version` и запустите Maven из корня проекта.

**Windows**

```powershell
.\mvnw.cmd verify "-DremoteShell.docker=true"
```

**Linux**

```bash
./mvnw verify -DremoteShell.docker=true
```

Тест поднимает свой стенд на loopback-адресах, собирает образ с заранее заданным `htop` и подставляет тестовый обработчик. Рабочие экземпляры из шага 5 и их секреты для него не используются. Образ потребует доступ к репозиторию контейнеров и пакетам Alpine, если они ещё не закешированы. Что именно проверяется, описано в разделе [Консоль и тесты](console-and-tests.md).

## Если запуск не удался

| Симптом | Что проверить |
| --- | --- |
| `UnsupportedClassVersionError` или `release version 21 not supported` | Сверьте `java -version` в терминале запуска и версию Java в выводе Maven Wrapper из шага 2. Они зависят от `PATH` и `JAVA_HOME` соответственно. |
| `Не найден файл конфигурации` | Проверьте текущую папку и имя `config.properties`. Абсолютный путь к JAR рабочую папку не меняет. |
| `В конфиге отсутствует ключ` | Сверьте набор параметров именно с ролью этого процесса. |
| `Unable to access jarfile` | Проверьте имя и расположение скопированного JAR и результат сборки. |
| `Address already in use` | Проверьте, остался ли запущенным предыдущий экземпляр. После смены порта обновите настройку на стороне, которая подключается к этому порту. |
| Client получает `Connection refused` | Проверьте запуск Relay, совпадение `admin.relay.port` и `relay.admin.port`, доступность адреса Relay из сети Client. |
| Relay сообщает об отказе в доступе | Сверьте `auth.secret` в Client и Relay, затем перезапустите процессы, которые читали конфиг до правки. |
| Client подключился, но сеанс сразу завершился | Посмотрите журнал Relay. Проверьте, что Agent запущен, `relay.agent.host` указывает на его машину, а `agent.port` совпадает с портом Agent. |
| `Произвольные команды запрещены` и код `2` | Это ожидаемый результат smoke-проверки рабочей сборки. |
| Тест `htop` пропущен | Добавьте параметр `-DremoteShell.docker=true` и убедитесь, что Docker доступен текущему пользователю. |
