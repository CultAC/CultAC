# CultAC • Алерты, Discohook и Discord-бот

## Быстрый старт

1. В `punishments.yml` найдите нужную группу проверок. Добавьте строку `- "5:5 [TEXT]"` в её список `commands`. Она сработает на 5-м, 10-м, 15-м активном нарушении группы и далее. Интервал 0 означает однократное действие.
2. В `alerts.yml` модуль `TEXT` отправляет сообщение подписанным сотрудникам и вызывает шаблон `violation` из `discord.yml`.
3. В `discord.yml` поставьте `enabled: true` и заполните `webhook`. Встроенное подключение `main` использует этот адрес. Можно указать имя переменной окружения в виде `"${CULT_WEBHOOK}"`.
4. Выполните `/cult reload`, затем `/cult testtemplate violation Steve`. Вместо Steve укажите отслеживаемого игрока в сети. Команда отправит карточку в реальный канал с отключёнными кнопками и упоминаниями.
5. Команда `/cult alerts test TEXT Steve` покажет вам состав модуля и отправит тестовые сообщения Discord. Она пропускает серверные команды и запись в историю. Обе проверки требуют права `cult.testwebhook`.

Если вы обновляете сервер, сохраните свои ключи и адреса. Перенесите недостающие секции из примера `discord.yml`. Файл `alerts.yml` создаётся автоматически. Старые `[alert]`, `[alert:ключ]`, `[webhook]`, `[proxy]`, `[log]`, `[console]`, `[warn]` и `[urgent]` продолжают работать. Если поставите `[TEXT]` рядом со старыми `[alert]` и `[webhook]`, придут дубли. Замените те строки, которые уже выполняет модуль. Сохраните нужные вам команды наказаний и запись в историю.

## Свой модуль в alerts.yml

```yaml
TEXT:
  enabled: true
  cooldown: 1000
  actions:
    - type: CHAT
      target: STAFF
      message: "<red>%player%</red> <gray>»</gray> %check% <yellow>x%vl%</yellow>"
    - type: DISCORD
      template: violation
      cooldown: 5000
    - type: CONSOLE
      message: "%player% | %check_name% | %group_flags%"
    - type: SOUND
      target: PERMISSION
      permission: cult.moderator
      sound: "minecraft:block.note_block.pling"
      pitch: 1.2
      volume: 0.6
      min-vl: 10
      max-ping: 200
```

Имена модулей чувствительны к регистру. Доступны латинские буквы, цифры, дефис и подчёркивание. Неизвестный модуль пропускается. Пауза `cooldown` задаётся в миллисекундах на игрока, правило и действие. Действие наследует паузу модуля, если не задана собственная. Ноль отключает паузу. `min-vl` задаёт минимум нарушений конкретной проверки, `max-ping` ограничивает пинг в мс. Чтобы выключить модуль или действие, задайте `enabled: false`.

| Тип | Что настраивать |
| --- | --- |
| CHAT, ACTIONBAR | Текст MiniMessage в `message`, получатели в `target` |
| TITLE | `message`, `subtitle`, `ticks`, `target` |
| BOSSBAR | `message`, `color`, `ticks`, `target` |
| SOUND | `sound`, `volume`, `pitch`, `target` |
| CONSOLE, PROXY | Текст `message` для журнала или штатной пересылки через прокси |
| DISCORD | Имя шаблона в `template` |
| LOG | Запись нарушения в историю CultAC |
| COMMAND | Серверная команда в `command`, например `"kick %player% Unfair advantage"` |
| MODULE | Вложенный модуль в `module`. Циклы запрещены, глубина до 8, максимум 64 действия |

Получатели — `STAFF` с включёнными алертами в своей области видимости, `PLAYER` для нарушителя, `ALL` для всех онлайн и `PERMISSION` для игроков с правом `permission`. Чат сотрудников использует штатную сетевую доставку Cult. Остальные эффекты работают локально и зависят от поддержки Adventure платформой. При иммунитете, в режиме наблюдения и во время паузы наказаний личные действия и команды пропускаются.

## Дизайн карточки

Откройте ссылку из `templates.violation.data` в браузере. Измените поля и оформление в [Discohook](https://discohook.org/), скопируйте адрес с `?data=` целиком и вставьте обратно в кавычках. Не добавляйте в редактор секреты. Данные из ссылки декодируются локально.

- `DISCOHOOK` принимает ссылку редактора или Base64. Короткая ссылка без `data` не поддерживается.
- `JSON` принимает строку с сообщением, массивом или объектом `messages`.
- `YAML` принимает `content`, `embed` или список `embeds` внутри шаблона. Можно также поместить сообщение в `data`.

В шаблонах доступны `%player%`, `%uuid%`, `%check%`, `%vl%`, `%verbose%`, `%server%`, `%world%`, `%brand%`, `%version%`, `%ping%`, `%tps%` и другие плейсхолдеры CultAC. Изображения указывайте ссылками. Загружаемые файлы не поддерживаются. Адреса вебхуков и кнопки из редактора не импортируются. В шаблоне до десяти сообщений. Кнопки добавляются к последнему. Для пинга роли укажите `role-id` в шаблоне и добавьте `<@&ID_РОЛИ>` в текст сообщения.

## Бот и кнопки

Добавьте бота на сервер Discord и дайте ему доступ к каналу, отправке сообщений и embed. Для обработки кнопок через Gateway оставьте поле Interactions Endpoint URL пустым. Задайте переменную окружения `CULT_DISCORD_TOKEN` в процессе запуска Minecraft. Используйте один экземпляр интеграции и одно подключение на токен. Замените три примера ID на свои.

```yaml
enabled: true
connections:
  staff:
    type: BOT
    token: "${CULT_DISCORD_TOKEN}"
    guild-id: "111111111111111111"
    channel-id: "222222222222222222"
permissions:
  moderator:
    roles: ["333333333333333333"]
    actions: [profile, acknowledge, kick]
button-actions:
  kick: "kick %player% Unfair advantage"
templates:
  violation:
    connection: staff
    format: YAML
    embed:
      title: "⚡ %player% • %check%"
      color: "#5865F2"
      timestamp: true
      fields:
        - {name: "VL", value: "%vl%", inline: true}
        - {name: "Пинг", value: "%ping% мс", inline: true}
    buttons:
      - {label: "Подробнее", style: PRIMARY, permission: moderator, action: profile}
      - {label: "Проверено", style: SUCCESS, permission: moderator, action: acknowledge}
      - {label: "Кикнуть", style: DANGER, permission: moderator, action: kick, confirm: true}
```

Чтобы сохранить дизайн Discohook, оставьте у шаблона `format: DISCOHOOK` и своё `data`, замените `connection` на `staff` и добавьте `buttons`. Доступны стили PRIMARY, SECONDARY, SUCCESS, DANGER и Unicode в `emoji`. Для дополнительного обычного вебхука создайте подключение типа `WEBHOOK` с полем `url`. Интерактивные кнопки требуют `BOT`.

Кнопка `profile` показывает нажавшему краткую сводку об игроке и нарушении. `acknowledge` закрывает обработку карточки. Другие действия используют фиксированные команды из `button-actions`. Подстановки в них ограничены `%player%`, `%uuid%` и `%moderator%` (Discord ID). Бот проверяет сервер, канал, роль и список разрешённых действий. По умолчанию команду нужно подтвердить за 30 секунд тому же модератору. Cult проверяет UUID, ник, присутствие и защиту игрока. Успешная передача команды не гарантирует, что сторонний плагин применил санкцию.

Кнопки действуют до 15 минут, первой принятой команды, отметки о проверке или перезагрузки. На подключение хранится до 4096 карточек и подтверждений. Старые кнопки могут оставаться видимыми, но повторно выполнить действие нельзя. Перезагрузка очищает очереди именованных подключений.
