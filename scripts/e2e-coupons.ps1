<#
.SYNOPSIS
    End-to-end check of coupons (DESIGN.md Section 2, order-service, Coupons,
    and promotion-service) across seven real processes.

.DESCRIPTION
    Runs identity-, catalog-, merchant-, inventory-, payment-, order- and
    promotion-service as real processes against a Compose Kafka and Redis. The
    commands it runs against them are services/README.md's, run as the README
    shows them (Assert-ReadmeCommands fails the run with exit 6 when one is no
    longer there):

      - "Trying catalog-service's REST API by hand": log in as Admin, onboard
        two merchants (the second as a variant), create the products, add stock;
      - "Trying promotion-service's coupon endpoints by hand": the merchant
        coupon (SPRING10, the second merchant's), the platform coupon
        (PLATFORM5, Admin's), Admin's coupon list (with size=100) and the
        deactivation;
      - "Trying order-service by hand" and its "Checking out with a coupon":
        the buyer, the tea shop's TEA10, the cart with 'tea10' and its
        checkout (key my-coupon-order-0001), the order views, the order lists,
        order.succeeded and order.failed, the console producer (with the topic
        swapped) and the consumer-group describe line (with --group);
      - "Looking at the data" (-Postgres): psql for orders and promotion.

    Scenarios, in the order they run (the letters are ROADMAP A10's):
      (a) A merchant coupon on a one-merchant cart: the README's TEA10 (10 %)
          sent as 'tea10': 202, SUCCEEDED, the buyer view shows couponCode
          TEA10 (exact case) and the shop's discount 0.90 of 9.00, the leg
          charged 8.10; order.succeeded has couponCode TEA10, one merchant,
          discount 0.90, amount 8.10, commission 0.41 (0.405 HALF_UP). The old
          total 9.00 is a 409 PRICE_CHANGED whose total is 8.10.
      (b) A platform coupon split over two merchants with a leftover cent: the
          README's PLATFORM5 (FIXED 5.00) over subtotals 4.50 and 9.00. The
          shares are 1.666... and 3.333..., floored to 1.66 and 3.33; the cent
          left goes to the larger remainder, the SMALLER merchant: 1.67 and
          3.33, charges 2.83 and 5.67, total 8.50, the legs summing to it.
          order.succeeded: both merchants, commissions 0.14 and 0.43.
      (d) A refused coupon for each of the four reasons, through the real
          chain: COUPON_NOT_FOUND (a code never created), COUPON_NOT_APPLICABLE
          (SPRING10, the other merchant's, on a tea-only cart),
          COUPON_INACTIVE (SPRING10 after the README's deactivate line) and
          COUPON_EXPIRED (BRIEF10, created at setup expiring 30 s later, used
          once Admin's list shows expired: true). Each: 409 COUPON_REFUSED, its
          reason, the fixed detail that never quotes the code, and the
          buyer's order count unchanged.
      (e) promotion-service stopped (force-killed), then started again. While
          it is down: a coupon checkout (key e2e-outage-0001) is 503
          PROMOTION_UNAVAILABLE and the buyer's order count is unchanged; (a)'s
          key and body still replay as 200 with (a)'s Location (a replay never
          calls promotion-service); a checkout without a coupon is 202. Then
          promotion-service starts: on H2 its coupons are gone (an in-memory
          database), so TEA10 is created again first; with -Postgres it is
          still there. The key that got the 503, with the same body, now gets
          202 and a NEW order: nothing was stored by the 503.
      (f) The usage count: a fresh coupon USE10, first on an order the decline
          card fails (FAILED, order.failed), then on one that succeeds. Admin's
          list is read every second until USE10's usageCount is 1 (limit
          -UsageTimeoutSeconds, 60 s; why it can take a while is printed), then
          promotion-service's group lag on order.succeeded is waited to 0, and
          the count must still be exactly 1: the failed order was not counted.
          Then the succeeded record is produced again, key and value byte for
          byte, with the README's console producer; once the lag is 0 again,
          the count is still 1 (the eventId is the primary key).
      (c) A fully comped order: TEAFREE (FIXED 50.00, capped at the 4.50
          subtotal), expectedTotal 0, a card number used nowhere else:
          SUCCEEDED, no charge leg, totalAmount 0.00, the line RESERVED, no
          order.merchant-charge.requested record for the order; TEAFREE's
          usageCount reaches 1 (same wait and limit as (f): counted at any
          discount); order.succeeded lists the merchant with discount 4.50,
          amount 0.00, commission 0.00 and no rate or transactionRef. At the
          end, that card number is in no record of any topic, in no service
          log and (-Postgres) in no stored value of orders or promotion.
      (g) A replay with the same key and a differently cased code: (a)'s key
          with ' Tea10 ' answers 200, (a)'s Location, one order; the same key
          with another code is 409 IDEMPOTENCY_KEY_REUSED.
    Last: order.succeeded.promotion-service.DLT is absent or empty;
    promotion-service's group lag on order.succeeded is 0; the buyer's order
    list counts every 202 of the run; with -Postgres no outbox row is PENDING
    and pg_dump of orders and promotion holds none of the card numbers used;
    no service log holds a card number used, the internal key, the fingerprint
    key, a database password or a bearer token of the run.

    (f) runs before (c), so the first wait for a usage count is (f)'s; and
    both run after (e), because on H2 the restart clears the counts.

    What it cannot show:
      - a single broker: no replication, no lost leader, no redelivery after a
        broker failover;
      - on H2, coupons surviving a promotion-service restart (the in-memory
        database is wiped; only -Postgres shows that), and a restart rewinds
        no group offset, so events read before it are never counted again;
      - the exact expiry boundary (now == expiresAt, end exclusive): only the
        tests, with an injected clock;
      - promotion-service giving an invalid answer (a wrong merchant set, a
        discount above a subtotal, more than 64 KB): only the tests, with a
        fake;
      - two concurrent first requests with one key, two promotion-service
        consumers sharing the partitions, and the dead-letter path of a
        malformed order.succeeded: the tests only.

    Processes: it stops only what it started: the PIDs it launched (and their
    child processes), and at the end a JVM still on a service port only if
    its command line is one this run launched and it started after the run
    began. A port already in use is reported with the PID and name of its
    owner, and the run stops with exit code 3 before starting anything; it
    never stops a process by port alone. It uses its own Compose project
    (basketry-e2e-coupons) and wipes only that project's data, before and
    after the run.

    Memory: it stops with exit code 7 when less than 2 GB is free (the number
    is printed either way). Every service gets JAVA_TOOL_OPTIONS=-Xmx384m, and
    "gradlew --stop" runs before the build. With Docker Desktop running it
    wants about 4.5 GB free.

    Secrets: the internal key, the fingerprint key and the database passwords
    are made for this run (New-Secret) and only passed through the
    environment; bearer tokens live only in variables. Nothing prints any of
    them, or a card number.

    Run it from PowerShell at the repo root, with Docker running:

        powershell -ExecutionPolicy Bypass -File scripts\e2e-coupons.ps1
        powershell -ExecutionPolicy Bypass -File scripts\e2e-coupons.ps1 -Postgres

    It needs ports 8080 to 8086, 9092 and 6379 free (BASKETRY_REDIS_PORT
    instead of 6379 if set; with -Postgres also 5432, or
    BASKETRY_POSTGRES_PORT). Logs go to build\e2e\coupons, emptied first.

    Exit codes:
        0  every check passed
        1  a check failed
        2  Docker is not running
        3  a port is busy (its owner is printed; nothing was started)
        4  Java 25 or the build is not available
        5  a service, Kafka, Redis or Postgres did not start in time
        6  services/README.md no longer has the commands this script runs
        7  less than 2 GB of memory is free

.PARAMETER TimeoutSeconds
    How long to wait for a service to start, a record to arrive, an order to
    be decided, or a consumer group's lag to reach 0.

.PARAMETER UsageTimeoutSeconds
    How long to wait for a coupon's usageCount after its order succeeded.

.PARAMETER Postgres
    Run order-service and promotion-service on the Compose Postgres (the
    others stay on in-memory H2 and are never restarted).
#>
param(
    [int]$TimeoutSeconds = 90,
    [int]$UsageTimeoutSeconds = 60,
    [switch]$Postgres
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'

$identityUrl = 'http://127.0.0.1:8080'
$catalogUrl = 'http://127.0.0.1:8081'
$merchantUrl = 'http://127.0.0.1:8082'
$inventoryUrl = 'http://127.0.0.1:8083'
$paymentUrl = 'http://127.0.0.1:8084'
$orderUrl = 'http://127.0.0.1:8085'
$promotionUrl = 'http://127.0.0.1:8086'
$servicePorts = @(8080, 8081, 8082, 8083, 8084, 8085, 8086)
$redisPort = 6379
if ($env:BASKETRY_REDIS_PORT) {
    $redisPort = [int]$env:BASKETRY_REDIS_PORT
}
$ports = @($servicePorts) + @(9092, $redisPort)
$postgresPort = 5432
if ($env:BASKETRY_POSTGRES_PORT) {
    $postgresPort = [int]$env:BASKETRY_POSTGRES_PORT
}
if ($Postgres) {
    $ports += $postgresPort
}
$minimumFreeMb = 2048
# Its own project: only its containers and volumes are ever started or deleted.
# The ports are the same as the other scripts', so still run one at a time.
$composeProject = 'basketry-e2e-coupons'
$compose = "docker compose -p $composeProject"
$composeServices = 'kafka redis'
if ($Postgres) {
    $compose = "$compose --profile postgres"
    $composeServices = 'kafka redis postgres'
}
$repoRoot = Split-Path -Parent $PSScriptRoot
# Its own folder: the log check must never read another run's or script's logs.
$logDir = Join-Path $repoRoot 'build\e2e\coupons'
$readmePath = Join-Path $repoRoot 'services\README.md'
$serviceHeap = '-Xmx384m'
$allServices = @('identity-service', 'catalog-service', 'merchant-service', 'inventory-service', 'payment-service', 'order-service', 'promotion-service')

# Card numbers. The mock approves any number not in its table. Each one used
# must reach no log line and (-Postgres) no stored value.
$readmeCard = '4000000000000002'
$sentinelCard = '4929117300568841'
$declineCard = '4000000000000010'
# Only the comped order's: it must reach no topic either (nothing is charged).
$compedCard = '4556737586899855'
$cardsUsed = @($readmeCard, $sentinelCard, $declineCard, $compedCard)

$topics = @{
    ChargeRequested = 'order.merchant-charge.requested'
    Charged = 'order.merchant.charged'
    Reserved = 'order.stock.reserved'
    Succeeded = 'order.succeeded'
    Failed = 'order.failed'
}
$resultTopicCount = 6
$promotionDlt = 'order.succeeded.promotion-service.DLT'
$promotionGroup = 'promotion-service'
$refusalDetail = 'The coupon cannot be used for this cart.'

# The commands exactly as services/README.md shows them, each on a line of its
# own (Assert-ReadmeCommands). The REST lines are single-quoted, so their
# variables are expanded only when they run.
$readmeCommands = [ordered]@{
    # "Trying catalog-service's REST API by hand"
    AdminLogin = '$admin = (Invoke-RestMethod -Method Post http://localhost:8080/auth/login -ContentType ''application/json'' -Body ''{"email":"admin-placeholder@basketry.example","password":"ChangeMe-Before-Deploy!"}'').accessToken'
    Onboard = '$onboarded = Invoke-RestMethod -Method Post http://localhost:8082/merchants -Headers @{ Authorization = "Bearer $admin" } -ContentType ''application/json'' -Body ''{"name":"Tea House","category":"Groceries","kycVerified":true,"commissionRate":5.00,"loginEmail":"tea@example.com","initialPassword":"Tea-Pass1"}'''
    ShopId = '$shopId = $onboarded.id'
    ShopLogin = '$shop = (Invoke-RestMethod -Method Post http://localhost:8080/auth/login -ContentType ''application/json'' -Body ''{"email":"tea@example.com","password":"Tea-Pass1"}'').accessToken'
    CreateProduct = '$productId = (Invoke-RestMethod -Method Post http://localhost:8081/products -Headers @{ Authorization = "Bearer $shop" } -ContentType ''application/json'' -Body ''{"name":"Green Tea","description":"Loose leaf, 100 g","category":"Drinks","price":4.50}'').id'
    ManageRead = 'Invoke-RestMethod "http://localhost:8081/manage/products/$productId" -Headers @{ Authorization = "Bearer $shop" }'
    AddStock = 'Invoke-RestMethod -Method Post "http://localhost:8083/stock/$productId/adjustments" -Headers @{ Authorization = "Bearer $shop" } -ContentType ''application/json'' -Body ''{"delta":10}'''
    # "Trying promotion-service's coupon endpoints by hand"
    Expiry = '$expiry = (Get-Date).ToUniversalTime().AddDays(30).ToString(''yyyy-MM-ddTHH:mm:ssZ'')'
    MerchantCoupon = '$coupon = Invoke-RestMethod -Method Post http://localhost:8086/coupons -Headers @{ Authorization = "Bearer $merchant" } -ContentType ''application/json'' -Body "{`"code`":`"spring10`",`"scope`":`"MERCHANT`",`"discountType`":`"PERCENTAGE`",`"discountValue`":10,`"expiresAt`":`"$expiry`"}"'
    PlatformCoupon = 'Invoke-RestMethod -Method Post http://localhost:8086/coupons -Headers @{ Authorization = "Bearer $admin" } -ContentType ''application/json'' -Body "{`"code`":`"PLATFORM5`",`"scope`":`"PLATFORM`",`"discountType`":`"FIXED`",`"discountValue`":5.00,`"expiresAt`":`"$expiry`"}"'
    AdminCoupons = 'Invoke-RestMethod "http://localhost:8086/coupons?page=0&size=10" -Headers @{ Authorization = "Bearer $admin" } | ConvertTo-Json -Depth 5'
    Deactivate = 'Invoke-RestMethod -Method Post "http://localhost:8086/coupons/$($coupon.id)/deactivate" -Headers @{ Authorization = "Bearer $merchant" }'
    # "Trying order-service by hand", with "Checking out with a coupon"
    Register = 'Invoke-RestMethod -Method Post http://localhost:8080/accounts/register -ContentType ''application/json'' -Body ''{"email":"buyer@example.com","password":"Buyer-Pass1"}'''
    BuyerLogin = '$buyer = (Invoke-RestMethod -Method Post http://localhost:8080/auth/login -ContentType ''application/json'' -Body ''{"email":"buyer@example.com","password":"Buyer-Pass1"}'').accessToken'
    Checkout = '$order = Invoke-WebRequest -UseBasicParsing -Method Post http://localhost:8085/orders/checkout -Headers @{ Authorization = "Bearer $buyer"; ''Idempotency-Key'' = $key } -ContentType ''application/json'' -Body $cart'
    TeaCoupon = 'Invoke-RestMethod -Method Post http://localhost:8086/coupons -Headers @{ Authorization = "Bearer $shop" } -ContentType ''application/json'' -Body "{`"code`":`"TEA10`",`"scope`":`"MERCHANT`",`"discountType`":`"PERCENTAGE`",`"discountValue`":10,`"expiresAt`":`"$expiry`"}"'
    CouponCart = '$cart = @{ lines = @(@{ productId = $productId; quantity = 2 }); couponCode = ''tea10''; cardNumber = ''4000000000000002''; expectedTotal = 8.10 } | ConvertTo-Json -Depth 3'
    CouponCheckout = '$order = Invoke-WebRequest -UseBasicParsing -Method Post http://localhost:8085/orders/checkout -Headers @{ Authorization = "Bearer $buyer"; ''Idempotency-Key'' = ''my-coupon-order-0001'' } -ContentType ''application/json'' -Body $cart'
    ReadOrderBuyer = 'Invoke-RestMethod "http://localhost:8085$($order.Headers.Location)" -Headers @{ Authorization = "Bearer $buyer" } | ConvertTo-Json -Depth 5'
    ReadOrderAdmin = 'Invoke-RestMethod "http://localhost:8085$($order.Headers.Location)" -Headers @{ Authorization = "Bearer $admin" } | ConvertTo-Json -Depth 5'
    ListOrders = 'Invoke-RestMethod http://localhost:8085/orders -Headers @{ Authorization = "Bearer $buyer" } | ConvertTo-Json -Depth 5'
    ReadSucceeded = "docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:29092 --topic $($topics.Succeeded) --from-beginning --property print.key=true --timeout-ms 10000"
    ReadFailed = "docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:29092 --topic $($topics.Failed) --from-beginning --property print.key=true --timeout-ms 10000"
    ProduceCharged = "docker compose exec kafka /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:29092 --topic $($topics.Charged) --property parse.key=true --property key.separator=`"|`""
    GroupStates = 'docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:29092 --describe --all-groups --state'
    # "Sending payment-service a request by hand"
    ReadCharged = "docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:29092 --topic $($topics.Charged) --from-beginning --property print.key=true --timeout-ms 10000"
    CreateTopic = "docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:29092 --create --if-not-exists --topic $($topics.ChargeRequested) --partitions 3 --replication-factor 1"
    # "Looking at the data"
    PsqlOrders = 'docker compose exec postgres psql -U orders orders'
    PsqlPromotion = 'docker compose exec postgres psql -U promotion promotion'
}
# The shell commands above, by the container they run in.
$composeExecPrefix = 'docker compose exec '

$script:startedProcesses = @()
$script:launchedCommandLines = @()
$script:composeStarted = $false
$script:serviceEnvironment = @{}
$script:secrets = @()
$script:fileNumber = 0
$script:steps = @()
$script:currentStep = $null
$script:nextOrderId = 1
$script:runStarted = Get-Date

class E2eFailure : System.Exception {
    [int]$ExitCode
    E2eFailure([string]$message, [int]$exitCode) : base($message) {
        $this.ExitCode = $exitCode
    }
}

function Stop-Check([string]$message, [int]$exitCode = 1) {
    throw [E2eFailure]::new($message, $exitCode)
}

# Each step's time is printed when the next one starts, and again in the summary.
function Close-Step {
    if ($null -ne $script:currentStep) {
        $seconds = [math]::Round(((Get-Date) - $script:currentStep.Started).TotalSeconds, 1)
        $script:steps += [pscustomobject]@{ Name = $script:currentStep.Name; Seconds = $seconds }
        Write-Host "    ($seconds s)"
        $script:currentStep = $null
    }
}

function Write-Step([string]$message) {
    Close-Step
    $script:currentStep = [pscustomobject]@{ Name = $message; Started = Get-Date }
    Write-Host "==> $message"
}

function Write-Pass([string]$message) {
    Write-Host "    ok: $message"
}

function Write-Info([string]$message) {
    Write-Host "    info: $message"
}

function Assert-True([bool]$condition, [string]$message) {
    if (-not $condition) {
        Stop-Check "Check failed: $message"
    }
    Write-Pass $message
}

# Through cmd so that native stderr is a plain redirect: in Windows PowerShell
# a redirected native error stream would stop this script.
function Invoke-Quietly([string]$commandLine, [string]$logFile) {
    if ($logFile) {
        & cmd.exe /c "$commandLine > `"$logFile`" 2>&1"
    } else {
        & cmd.exe /c "$commandLine > nul 2>&1"
    }
    return $LASTEXITCODE
}

function Test-PortBusy([int]$port) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $connecting = $client.BeginConnect('127.0.0.1', $port, $null, $null)
        if (-not $connecting.AsyncWaitHandle.WaitOne(500)) {
            return $false
        }
        $client.EndConnect($connecting)
        return $true
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

# Who listens on a port: "PID 1234 (java)", for the message only. Never used to stop anything.
function Get-PortOwner([int]$port) {
    $owners = @(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -Unique)
    if ($owners.Count -eq 0) {
        return 'owner unknown'
    }
    $named = foreach ($owner in $owners) {
        $process = Get-Process -Id $owner -ErrorAction SilentlyContinue
        if ($null -eq $process) { "PID $owner" } else { "PID $owner ($($process.ProcessName))" }
    }
    return ($named -join ', ')
}

function New-Secret {
    $bytes = New-Object byte[] 32
    $random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $random.GetBytes($bytes)
    $random.Dispose()
    $secret = -join ($bytes | ForEach-Object { $_.ToString('x2') })
    $script:secrets += $secret
    return $secret
}

function Write-Utf8NoBom([string]$path, [string]$text) {
    [System.IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding($false)))
}

function New-LogFile([string]$label) {
    $script:fileNumber++
    return Join-Path $logDir ('{0:D3}-{1}' -f $script:fileNumber, ($label -replace '[^A-Za-z0-9._-]', '_'))
}

function Get-Seconds([datetime]$since) {
    return [math]::Round(((Get-Date) - $since).TotalSeconds, 1)
}

# ---- The README commands -----------------------------------------------------

# A README shell command, turned into the one this script runs. The only changes
# are the Compose project, and -T for a command whose input comes from a file.
function Get-RunnableCommand([string]$readmeCommand, [switch]$FromFile) {
    if (-not $readmeCommand.StartsWith($composeExecPrefix)) {
        Stop-Check "Script error: '$readmeCommand' does not start with '$composeExecPrefix'"
    }
    $exec = 'exec'
    if ($FromFile) {
        $exec = 'exec -T'
    }
    return "$compose $exec " + $readmeCommand.Substring($composeExecPrefix.Length)
}

# One README command with exact parts swapped (old, new, old, new ...). Each
# part must occur exactly once.
function Get-VariantCommand([string]$readmeCommand) {
    $command = $readmeCommand
    for ($i = 0; $i -lt $args.Count; $i += 2) {
        $old = [string]$args[$i]
        $new = [string]$args[$i + 1]
        $count = ([regex]::Matches($command, [regex]::Escape($old))).Count
        if ($count -ne 1) {
            Stop-Check "Script error: '$old' occurs $count times in a README command"
        }
        $command = $command.Replace($old, $new)
    }
    return $command
}

# The README's console consumer line for one topic, built from a README line by
# swapping only the topic.
function Get-ReadCommand([string]$topic) {
    if ($topic -eq $topics.Succeeded) { return $readmeCommands.ReadSucceeded }
    if ($topic -eq $topics.Failed) { return $readmeCommands.ReadFailed }
    if ($topic -eq $topics.Charged) { return $readmeCommands.ReadCharged }
    return Get-VariantCommand $readmeCommands.ReadCharged "--topic $($topics.Charged) " "--topic $topic "
}

function Assert-ReadmeCommands {
    $lines = Get-Content -Path $readmePath -Encoding UTF8 | ForEach-Object { $_.TrimEnd() }
    $missing = @($readmeCommands.Keys | Where-Object { $lines -notcontains $readmeCommands[$_] })
    if ($missing.Count -gt 0) {
        $shown = ($missing | ForEach-Object { "    $_" }) -join "`n"
        Stop-Check "services/README.md no longer has these commands (named as in this script), each on a line of its own:`n$shown" 6
    }
    Write-Pass "services/README.md has all $($readmeCommands.Count) commands this script runs"
}

# ---- Kafka -------------------------------------------------------------------

# Records are "key|value" lines in a UTF-8 file without a BOM: a BOM would become
# part of the first key. No JSON is ever put on a command line.
function Send-Records([string]$readmeCommand, [string[]]$records, [string]$label) {
    $recordFile = New-LogFile "$label.records.txt"
    Write-Utf8NoBom $recordFile (($records -join "`n") + "`n")
    $out = New-LogFile "$label.log"
    $command = Get-RunnableCommand $readmeCommand -FromFile
    & cmd.exe /c "$command < `"$recordFile`" > `"$out`" 2>&1"
    if ($LASTEXITCODE -ne 0) {
        Stop-Check "Producing '$label' failed (exit $LASTEXITCODE); see $out"
    }
    Write-Pass "produced $($records.Count) record(s) to $label"
}

# "key TAB value" lines of a console consumer.
function ConvertFrom-ConsumerOutput([string]$path) {
    $records = @()
    foreach ($line in [System.IO.File]::ReadAllLines($path)) {
        $parts = $line.Split("`t")
        if ($parts.Count -ge 2) {
            $records += [pscustomobject]@{ Key = $parts[0]; Value = ($parts[1..($parts.Count - 1)] -join "`t") }
        }
    }
    return $records
}

# Every record of several topics, from their beginning, five readers at a time
# (each is a JVM in the broker's container): each stops 10 s after its last
# record. Returns topic -> records.
function Read-Topics([string[]]$topicNames) {
    $result = @{}
    for ($start = 0; $start -lt $topicNames.Count; $start += 5) {
        $batch = @($topicNames[$start..([math]::Min($start + 4, $topicNames.Count - 1))])
        $running = @()
        foreach ($topic in $batch) {
            $out = New-LogFile "$topic.out.txt"
            $err = New-LogFile "$topic.err.txt"
            $command = Get-RunnableCommand (Get-ReadCommand $topic)
            $process = Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', "`"$command > `"$out`" 2> `"$err`"`"" `
                -WindowStyle Hidden -PassThru
            $script:startedProcesses += [pscustomobject]@{ Name = "reader of $topic"; Process = $process; Id = $process.Id }
            $running += [pscustomobject]@{ Topic = $topic; Process = $process; Out = $out }
        }
        foreach ($reader in $running) {
            if (-not $reader.Process.WaitForExit(120000)) {
                Stop-ProcessTree $reader.Process.Id
                Stop-Check "Reading $($reader.Topic) did not finish within 120 s (a console consumer stops 10 s after its last record); see $($reader.Out)"
            }
            $script:startedProcesses = @($script:startedProcesses | Where-Object { $_.Id -ne $reader.Process.Id })
            $result[$reader.Topic] = @(ConvertFrom-ConsumerOutput $reader.Out)
        }
    }
    return $result
}

# Reads the topics again until each has at least the wanted number of records
# for the key: $wanted is topic -> count. Returns topic -> that key's records.
function Wait-ForRecords([hashtable]$wanted, [string]$key) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $started = Get-Date
    do {
        $all = Read-Topics @($wanted.Keys)
        $mine = @{}
        $short = @()
        foreach ($topic in $wanted.Keys) {
            $mine[$topic] = @($all[$topic] | Where-Object { $_.Key -eq $key })
            if ($mine[$topic].Count -lt $wanted[$topic]) {
                $short += $topic
            }
        }
        if ($short.Count -eq 0) {
            $counts = ($wanted.Keys | Sort-Object | ForEach-Object { "$_ $($mine[$_].Count)" }) -join ', '
            Write-Pass "records for order $key read in $(Get-Seconds $started) s: $counts"
            return $mine
        }
    } while ((Get-Date) -lt $deadline)
    Stop-Check "Within $TimeoutSeconds s, order $key did not get the records wanted on: $($short -join ', ') (the outbox relay publishes within a second or two)"
}

function Get-Values($records) {
    return @($records | ForEach-Object { $_.Value | ConvertFrom-Json })
}

function Get-TopicNames {
    $listOut = New-LogFile 'topics.txt'
    $list = Get-VariantCommand $readmeCommands.CreateTopic "--create --if-not-exists --topic $($topics.ChargeRequested) --partitions 3 --replication-factor 1" '--list'
    if ((Invoke-Quietly (Get-RunnableCommand $list) $listOut) -ne 0) {
        Stop-Check "Listing the topics failed; see $listOut"
    }
    return @([System.IO.File]::ReadAllLines($listOut) | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
}

# order-service's consumer group (its six result listeners are the members)
# Stable; the README's describe line.
function Wait-ForStableOrderGroup([string]$why) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $started = Get-Date
    $command = Get-RunnableCommand $readmeCommands.GroupStates
    $state = $null
    do {
        $out = New-LogFile 'consumer-groups.txt'
        Invoke-Quietly $command $out | Out-Null
        $state = $null
        foreach ($line in [System.IO.File]::ReadAllLines($out)) {
            $tokens = @($line.Trim() -split '\s+')
            if ($tokens.Count -ge 3 -and $tokens[0] -eq 'order-service') {
                $state = [pscustomobject]@{ State = $tokens[$tokens.Count - 2]; Members = $tokens[$tokens.Count - 1] }
            }
        }
        if ($null -ne $state -and $state.State -eq 'Stable' -and $state.Members -eq "$resultTopicCount") {
            Write-Pass "the consumer group order-service is Stable with its $resultTopicCount members ($why; checked in $(Get-Seconds $started) s)"
            return
        }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    $shown = if ($null -eq $state) { 'not listed' } else { "$($state.State), $($state.Members) member(s)" }
    Stop-Check "the consumer group order-service was not Stable with $resultTopicCount members within $TimeoutSeconds s ($why): $shown"
}

# promotion-service's lag on order.succeeded, from the README's describe line
# with --group: $null while the group has not committed every partition that
# has records, else the sum of the partitions' lag.
function Get-PromotionLag {
    $command = Get-RunnableCommand (Get-VariantCommand $readmeCommands.GroupStates '--all-groups --state' "--group $promotionGroup")
    $out = New-LogFile 'promotion-lag.txt'
    Invoke-Quietly $command $out | Out-Null
    $rows = 0
    $lag = 0
    foreach ($line in [System.IO.File]::ReadAllLines($out)) {
        $tokens = @($line.Trim() -split '\s+')
        if ($tokens.Count -ge 6 -and $tokens[0] -eq $promotionGroup -and $tokens[1] -eq $topics.Succeeded) {
            $rows++
            if ($tokens[3] -eq '-') {
                if ($tokens[4] -ne '0') {
                    return $null
                }
            } else {
                $lag += [long]$tokens[5]
            }
        }
    }
    if ($rows -eq 0) {
        return $null
    }
    return $lag
}

function Wait-ForPromotionLag([string]$why) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $started = Get-Date
    do {
        $lag = Get-PromotionLag
        if ($lag -eq 0) {
            Write-Pass "promotion-service's group lag on $($topics.Succeeded) is 0 ($why; after $(Get-Seconds $started) s)"
            return
        }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    $shown = if ($null -eq $lag) { 'no committed offset on a partition with records, or no group' } else { "lag $lag" }
    Stop-Check "promotion-service's group lag on $($topics.Succeeded) did not reach 0 within $TimeoutSeconds s ($why): $shown. Its listener commits after each record; see promotion-service*.log"
}

# ---- The services ------------------------------------------------------------

# The variables in $script:serviceEnvironment[$name] are set only while the
# process starts, so they reach that one service and stay out of this session.
function Start-Service-Jar([string]$name, [string]$logName = $name) {
    $jar = Get-ChildItem (Join-Path $repoRoot "services\$name\build\libs") -Filter '*.jar' |
        Where-Object { $_.Name -notlike '*-plain.jar' } |
        Select-Object -First 1
    if ($null -eq $jar) {
        Stop-Check "No boot jar found for $name" 4
    }
    $environment = $script:serviceEnvironment[$name]
    $arguments = @('-jar', "`"$($jar.FullName)`"")
    try {
        foreach ($variable in $environment.Keys) {
            Set-Item "Env:\$variable" $environment[$variable]
        }
        $process = Start-Process -FilePath 'java' -ArgumentList $arguments `
            -WorkingDirectory $repoRoot -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $logDir "$logName.out.log") `
            -RedirectStandardError (Join-Path $logDir "$logName.err.log")
    } finally {
        foreach ($variable in $environment.Keys) {
            Remove-Item "Env:\$variable" -ErrorAction SilentlyContinue
        }
    }
    $script:startedProcesses += [pscustomobject]@{ Name = $name; Process = $process; Id = $process.Id }
    $script:launchedCommandLines += $jar.FullName
    Write-Pass "$name started, PID $($process.Id)"
    return $process
}

# Any HTTP answer counts, including 401: it means the service is listening.
function Wait-ForService([string]$name, [string]$url, $process) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if ($process.HasExited) {
            Stop-Check "$name exited during startup (code $($process.ExitCode)); see $logDir" 5
        }
        try {
            Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 2 | Out-Null
            Write-Pass "$name is up"
            return
        } catch [System.Net.WebException] {
            if ($null -ne $_.Exception.Response) {
                Write-Pass "$name is up"
                return
            }
        }
        Start-Sleep -Milliseconds 500
    }
    Stop-Check "$name did not start within $TimeoutSeconds s; see $logDir" 5
}

function Wait-ForHealth([string]$name, [string]$url, $process) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if ($process.HasExited) {
            Stop-Check "$name exited during startup (code $($process.ExitCode)); see $logDir" 5
        }
        try {
            $health = Invoke-RestMethod -Uri "$url/actuator/health" -TimeoutSec 2
            if ($health.status -eq 'UP') {
                Write-Pass "$name is UP"
                return
            }
        } catch {
            # Not listening yet.
        }
        Start-Sleep -Milliseconds 500
    }
    Stop-Check "$name did not start within $TimeoutSeconds s; see $logDir" 5
}

function Start-WithHealth([string]$name, [string]$url, [string]$logName = $name) {
    $process = Start-Service-Jar $name $logName
    Wait-ForHealth $name $url $process
    return $process
}

# Stops one service this script started (by its PID), and forgets it. A forced
# stop: its consumers never leave their groups, as after a crash.
function Stop-StartedService([string]$name, [int]$port) {
    foreach ($started in @($script:startedProcesses | Where-Object { $_.Name -eq $name })) {
        Stop-ProcessTree $started.Id
        $started.Process.WaitForExit(15000) | Out-Null
        Write-Pass "force-stopped $name (PID $($started.Id))"
    }
    $script:startedProcesses = @($script:startedProcesses | Where-Object { $_.Name -ne $name })
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while (Test-PortBusy $port) {
        if ((Get-Date) -gt $deadline) {
            Stop-Check "Port $port is still busy $TimeoutSeconds s after stopping $name ($(Get-PortOwner $port))" 5
        }
        Start-Sleep -Milliseconds 250
    }
}

# Children first. Win32_Process is the only source of parent ids here, and a
# parent id can be stale, so the tree starts from a process this script started.
function Stop-ProcessTree([int]$processId) {
    $children = Get-CimInstance Win32_Process -Filter "ParentProcessId = $processId"
    foreach ($child in $children) {
        Stop-ProcessTree ([int]$child.ProcessId)
    }
    Stop-Process -Id $processId -Force -ErrorAction SilentlyContinue
}

function Stop-Everything {
    foreach ($started in $script:startedProcesses) {
        if ($started.Process.HasExited) {
            Write-Host "    $($started.Name) (PID $($started.Id)) had already exited"
        } else {
            Stop-ProcessTree $started.Id
            Write-Host "    stopped $($started.Name) (PID $($started.Id))"
        }
    }
    $script:startedProcesses = @()
    if ($script:composeStarted) {
        # -v: Kafka and Postgres keep data in volumes, and the next run must start empty.
        Invoke-Quietly "$compose down -v" (Join-Path $logDir 'compose-down.log') | Out-Null
        Write-Host "    stopped Compose project $composeProject and deleted its data"
    }
    # A JVM still on a service port is stopped only if it is this run's own: its
    # command line holds a jar this run launched, and it started after the run
    # began. Anything else is reported and left alone.
    foreach ($port in $servicePorts) {
        $owners = @(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -Unique)
        foreach ($owner in $owners) {
            $process = Get-CimInstance Win32_Process -Filter "ProcessId = $owner"
            if ($null -eq $process) { continue }
            $ours = $false
            foreach ($jar in $script:launchedCommandLines) {
                if ($null -ne $process.CommandLine -and $process.CommandLine.Contains($jar) -and $process.CreationDate -ge $script:runStarted) {
                    $ours = $true
                }
            }
            if ($ours) {
                Stop-Process -Id $owner -Force -ErrorAction SilentlyContinue
                Write-Host "    stopped a JVM this run launched, still on port $port (PID $owner)"
            } else {
                Write-Host "    left alone: port $port is held by PID $owner ($($process.Name)), which this run did not launch"
            }
        }
    }
}

# The README's psql line (-T, the statement from a file), unaligned and tuples only.
function Invoke-Psql([string]$readmeCommand, [string]$sql) {
    $sqlFile = New-LogFile 'psql.sql'
    Write-Utf8NoBom $sqlFile ($sql + "`n")
    $out = New-LogFile 'psql.txt'
    $command = (Get-RunnableCommand $readmeCommand -FromFile) + ' -At -v ON_ERROR_STOP=1'
    & cmd.exe /c "$command < `"$sqlFile`" > `"$out`" 2>&1"
    if ($LASTEXITCODE -ne 0) {
        Stop-Check "psql failed (exit $LASTEXITCODE); see $out"
    }
    return ([System.IO.File]::ReadAllText($out)).Trim()
}

function Read-Shared([string]$path) {
    $stream = New-Object System.IO.FileStream($path, 'Open', 'Read', 'ReadWrite')
    try {
        return (New-Object System.IO.StreamReader($stream)).ReadToEnd()
    } finally {
        $stream.Dispose()
    }
}

# ---- Merchants, products, stock, coupons -------------------------------------------

# The README's product line with another name and price, as the given merchant.
function New-Product([string]$token, [string]$name, [string]$price) {
    $shop = $token
    $command = Get-VariantCommand $readmeCommands.CreateProduct '"name":"Green Tea"' "`"name`":`"$name`"" '"price":4.50' "`"price`":$price"
    Invoke-Expression $command
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $managed = Invoke-Expression $readmeCommands.ManageRead
        if ($managed.stockRow -eq 'CREATED') {
            Write-Pass "product $productId ($name, $price) created; its stock row is CREATED"
            return [long]$productId
        }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    Stop-Check "the stock row of product $productId was not CREATED within $TimeoutSeconds s (inventory-service creates it from catalog.product.created)"
}

# The README's adjustment line with another delta.
function Add-Stock([string]$token, [long]$product, [int]$delta) {
    $shop = $token
    $productId = $product
    $after = Invoke-Expression (Get-VariantCommand $readmeCommands.AddStock '{"delta":10}' "{`"delta`":$delta}")
    Write-Pass "product $product has $($after.quantity) unit(s)"
}

# The README's TEA10 line as the given merchant, with another code, discount or
# expiry swapped in. Returns the coupon as promotion-service answered it.
function New-MerchantCoupon([string]$token, [string]$code, [string]$type, [string]$value, [string]$expiresAt) {
    $shop = $token
    $expiry = $expiresAt
    $command = Get-VariantCommand $readmeCommands.TeaCoupon '`"TEA10`"' "``""$code``""" '`"PERCENTAGE`"' "``""$type``""" '`"discountValue`":10,' "``""discountValue``"":$value,"
    $created = Invoke-Expression $command
    Write-Pass "coupon $($created.code) (id $($created.id), MERCHANT $($created.merchantId), $($created.discountType) $($created.discountValue)) created"
    return $created
}

# Every coupon, from Admin's list (the README line with size=100).
function Get-Coupons {
    $page = (Invoke-Expression (Get-VariantCommand $readmeCommands.AdminCoupons 'size=10"' 'size=100"')) | ConvertFrom-Json
    return $page
}

function Get-Coupon([long]$id) {
    $found = @((Get-Coupons).content | Where-Object { [long]$_.id -eq $id })
    if ($found.Count -ne 1) {
        Stop-Check "Admin's coupon list has no coupon $id"
    }
    return $found[0]
}

# Polls Admin's list every second until the coupon's usageCount is $want; the
# wait starts once the order is seen SUCCEEDED.
function Wait-ForUsage([long]$id, [string]$code, [long]$want, [string]$why) {
    $deadline = (Get-Date).AddSeconds($UsageTimeoutSeconds)
    $started = Get-Date
    do {
        $usage = [long](Get-Coupon $id).usageCount
        if ($usage -eq $want) {
            Write-Pass "$code's usageCount is $want after $(Get-Seconds $started) s of waiting ($why)"
            return
        }
        if ($usage -gt $want) {
            Stop-Check "Check failed: $code's usageCount is $usage, more than $want ($why)"
        }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    Stop-Check "Check failed: $code's usageCount did not reach $want within $UsageTimeoutSeconds s ($why); it is $usage. promotion-service's listener notices order.succeeded within 10 s of the topic's creation (metadata.max.age.ms), joins its group (after a restart, once the killed member's session has expired) and counts each event when it reads it; see promotion-service*.log"
}

# ---- Orders --------------------------------------------------------------------

# Runs a checkout line (the README's) with $cart and $key in scope. Returns the
# status, the Location, the body (parsed) and, for a new order, its orderId
# (order-service's sequence counts up by one; checked against the events).
function Invoke-CheckoutLine([string]$command, [string]$cart, [string]$key) {
    try {
        Invoke-Expression $command
        $answer = [pscustomobject]@{
            Status = [int]$order.StatusCode
            Location = [string]$order.Headers.Location
            Body = ($order.Content | ConvertFrom-Json)
            OrderId = $null
        }
    } catch [System.Net.WebException] {
        if ($null -eq $_.Exception.Response) {
            throw
        }
        $text = (New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream())).ReadToEnd()
        return [pscustomobject]@{ Status = [int]$_.Exception.Response.StatusCode; Location = $null; Body = ($text | ConvertFrom-Json); OrderId = $null }
    }
    if ($answer.Status -eq 202) {
        $answer.OrderId = $script:nextOrderId
        $script:nextOrderId++
    }
    return $answer
}

# The README's checkout line with this script's cart (a coupon when given) and key.
function Invoke-Checkout($lines, [string]$coupon, [string]$card, [decimal]$expectedTotal, [string]$key) {
    $body = [ordered]@{ lines = @($lines) }
    if ($coupon) {
        $body.couponCode = $coupon
    }
    $body.cardNumber = $card
    $body.expectedTotal = $expectedTotal
    $cart = $body | ConvertTo-Json -Depth 3 -Compress
    return Invoke-CheckoutLine $readmeCommands.Checkout $cart $key
}

# The README's order line, as its buyer or as Admin, parsed.
function Get-Order([string]$location, [string]$view) {
    $order = [pscustomobject]@{ Headers = @{ Location = $location } }
    $command = $readmeCommands.ReadOrderBuyer
    if ($view -eq 'admin') {
        $command = $readmeCommands.ReadOrderAdmin
    }
    return (Invoke-Expression $command) | ConvertFrom-Json
}

# The buyer's orders, from the README's list line.
function Get-BuyerOrderCount {
    return [long]((Invoke-Expression $readmeCommands.ListOrders) | ConvertFrom-Json).totalElements
}

# Polls the Admin view until $done is true for it; returns that view.
function Wait-ForOrder([string]$location, [scriptblock]$done, [string]$what) {
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $started = Get-Date
    do {
        $view = Get-Order $location 'admin'
        if (& $done $view) {
            Write-Pass "the order $what, after $(Get-Seconds $started) s"
            return $view
        }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    Stop-Check "the order did not reach '$what' within $TimeoutSeconds s (last status $($view.status)); payment-service and inventory-service answer within a second or two"
}

function Get-BuyerMerchant($view, [long]$merchantId) {
    return @($view.merchants | Where-Object { [long]$_.merchantId -eq $merchantId })[0]
}

# The order.succeeded records of one order must name it.
function Assert-EventNamesOrder($values, [string]$reference, [long]$orderId) {
    foreach ($value in $values) {
        if ($value.orderReference -ne $reference -or [long]$value.orderId -ne $orderId) {
            Stop-Check "Script error: order $orderId was expected to be $reference, but its event names $($value.orderReference) (order ids no longer count up by one?)"
        }
    }
}

# One order.succeeded for the order, parsed.
function Get-SucceededEvent($answer) {
    $records = Wait-ForRecords @{ $topics.Succeeded = 1 } "$($answer.OrderId)"
    $values = @(Get-Values $records[$topics.Succeeded])
    Assert-EventNamesOrder $values $answer.Body.reference $answer.OrderId
    Assert-True ($values.Count -eq 1) "one order.succeeded for order $($answer.OrderId)"
    return [pscustomobject]@{ Value = $values[0]; Record = $records[$topics.Succeeded][0] }
}

function Assert-Refused($answer, [string]$reason, [string]$code) {
    Assert-True ($answer.Status -eq 409 -and $answer.Body.code -eq 'COUPON_REFUSED' -and $answer.Body.reason -ceq $reason) "'$code' is 409 COUPON_REFUSED with reason $reason"
    Assert-True ($answer.Body.detail -ceq $refusalDetail -and -not $answer.Body.detail.ToUpperInvariant().Contains($code.ToUpperInvariant())) "its detail is the fixed '$refusalDetail', which does not quote the code"
}

# ---- The check -----------------------------------------------------------------

function Invoke-Check {
    Write-Step 'Checking prerequisites'
    Assert-ReadmeCommands
    $freeMb = [math]::Round((Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory / 1024)
    Write-Info "free memory: $freeMb MB (at least $minimumFreeMb MB needed; about 4.5 GB wanted)"
    if ($freeMb -lt $minimumFreeMb) {
        Stop-Check "Only $freeMb MB of memory is free, below $minimumFreeMb MB. Close something and run this again; nothing was started." 7
    }
    if ((Invoke-Quietly 'docker info' $null) -ne 0) {
        Stop-Check 'Docker is not running. Start Docker Desktop and run this again.' 2
    }
    Write-Pass 'Docker is running'

    $busy = @($ports | Where-Object { Test-PortBusy $_ })
    if ($busy.Count -gt 0) {
        $shown = ($busy | ForEach-Object { "port $_ ($(Get-PortOwner $_))" }) -join '; '
        Stop-Check "Busy: $shown. This script stops only what it started, so it stopped nothing; free the port(s) and run this again." 3
    }
    Write-Pass "ports $($ports -join ', ') are free"

    # A run that was killed may have left its own project behind; nothing else is touched.
    if (Test-Path $logDir) {
        Remove-Item -Recurse -Force $logDir
    }
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null
    Invoke-Quietly "docker compose -p $composeProject --profile postgres down -v" (Join-Path $logDir 'compose-cleanup.log') | Out-Null

    Invoke-Quietly 'java -version' (Join-Path $logDir 'java-version.log') | Out-Null
    if (-not (Select-String -Path (Join-Path $logDir 'java-version.log') -Pattern 'version "25' -Quiet)) {
        Stop-Check 'Java 25 must be the java on PATH.' 4
    }
    Write-Pass 'Java 25 is on PATH'

    Write-Step 'Building the seven services'
    # Gradle daemons left by IDEs or earlier builds hold memory the seven services need.
    Invoke-Quietly '.\gradlew.bat --stop' (Join-Path $logDir 'gradle-stop.log') | Out-Null
    Write-Pass 'Gradle daemons stopped'
    $tasks = ($allServices | ForEach-Object { ":$($_):bootJar" }) -join ' '
    $build = Invoke-Quietly ".\gradlew.bat --no-daemon --console=plain $tasks" (Join-Path $logDir 'build.log')
    if ($build -ne 0) {
        Stop-Check "The build failed; see $logDir\build.log" 4
    }
    Write-Pass 'boot jars built'

    $apiKey = New-Secret
    $fingerprintKey = New-Secret
    $script:serviceEnvironment = @{
        'identity-service' = @{ BASKETRY_INTERNAL_API_KEY = $apiKey }
        'catalog-service' = @{ BASKETRY_INTERNAL_API_KEY = $apiKey }
        'merchant-service' = @{ BASKETRY_INTERNAL_API_KEY = $apiKey }
        'inventory-service' = @{ BASKETRY_INTERNAL_API_KEY = $apiKey }
        'payment-service' = @{}
        'order-service' = @{ BASKETRY_INTERNAL_API_KEY = $apiKey; BASKETRY_ORDER_FINGERPRINT_KEY = $fingerprintKey }
        'promotion-service' = @{ BASKETRY_INTERNAL_API_KEY = $apiKey }
    }
    # Seven JVMs at once: a fixed heap each keeps the run's memory predictable.
    foreach ($environment in $script:serviceEnvironment.Values) {
        $environment.JAVA_TOOL_OPTIONS = $serviceHeap
    }
    $composeEnvironment = @{}
    $infrastructure = 'Kafka and Redis'
    if ($Postgres) {
        $infrastructure = 'Kafka, Redis and Postgres'
        $passwords = @{ orders = New-Secret; promotion = New-Secret }
        # Every database's password is this run's own, as the init script creates them all.
        $composeEnvironment = @{
            BASKETRY_POSTGRES_ADMIN_PASSWORD = New-Secret
            BASKETRY_IDENTITY_DB_PASSWORD = New-Secret
            BASKETRY_MERCHANT_DB_PASSWORD = New-Secret
            BASKETRY_CATALOG_DB_PASSWORD = New-Secret
            BASKETRY_PAYMENT_DB_PASSWORD = New-Secret
            BASKETRY_INVENTORY_DB_PASSWORD = New-Secret
            BASKETRY_ORDER_DB_PASSWORD = $passwords.orders
            BASKETRY_PROMOTION_DB_PASSWORD = $passwords.promotion
        }
        foreach ($pair in @(@('order-service', 'orders'), @('promotion-service', 'promotion'))) {
            $environment = $script:serviceEnvironment[$pair[0]]
            $environment.SPRING_PROFILES_ACTIVE = 'postgres'
            $environment.BASKETRY_POSTGRES_PORT = "$postgresPort"
            $environment.BASKETRY_DB_PASSWORD = $passwords[$pair[1]]
        }
    }

    Write-Step "Starting $infrastructure"
    $script:composeStarted = $true
    try {
        foreach ($variable in $composeEnvironment.Keys) {
            Set-Item "Env:\$variable" $composeEnvironment[$variable]
        }
        $up = Invoke-Quietly "$compose up -d --wait $composeServices" (Join-Path $logDir 'compose-up.log')
    } finally {
        foreach ($variable in $composeEnvironment.Keys) {
            Remove-Item "Env:\$variable" -ErrorAction SilentlyContinue
        }
    }
    if ($up -ne 0) {
        Stop-Check "$infrastructure did not start; see $logDir\compose-up.log" 5
    }
    Write-Pass "$infrastructure ready (healthchecks passed)"

    Write-Step 'Starting the seven services'
    $identity = Start-Service-Jar 'identity-service'
    $merchantProcess = Start-Service-Jar 'merchant-service'
    $inventory = Start-Service-Jar 'inventory-service'
    $payment = Start-Service-Jar 'payment-service'
    $promotion = Start-Service-Jar 'promotion-service'
    Wait-ForService 'identity-service' "$identityUrl/.well-known/jwks.json" $identity
    Wait-ForService 'merchant-service' "$merchantUrl/merchants" $merchantProcess
    Wait-ForHealth 'inventory-service' $inventoryUrl $inventory
    Wait-ForHealth 'payment-service' $paymentUrl $payment
    Wait-ForHealth 'promotion-service' $promotionUrl $promotion
    Start-WithHealth 'catalog-service' $catalogUrl | Out-Null
    Start-WithHealth 'order-service' $orderUrl | Out-Null

    Write-Step 'Two merchants, two products, stock, a buyer and the coupons, with the README commands'
    # The README's own lines, run in this scope so that each one sees the
    # variables the previous ones set.
    Invoke-Expression $readmeCommands.AdminLogin
    Invoke-Expression $readmeCommands.Onboard
    Invoke-Expression $readmeCommands.ShopId
    Invoke-Expression $readmeCommands.ShopLogin
    $merchantA = [long]$shopId
    $tokenA = $shop
    Invoke-Expression (Get-VariantCommand $readmeCommands.Onboard '$onboarded =' '$onboardedB =' '"name":"Tea House"' '"name":"Spice Market"' '"commissionRate":5.00' '"commissionRate":7.50' '"loginEmail":"tea@example.com","initialPassword":"Tea-Pass1"' '"loginEmail":"spice@example.com","initialPassword":"Spice-Pass1"')
    Invoke-Expression (Get-VariantCommand $readmeCommands.ShopLogin '$shop =' '$shopB =' '"email":"tea@example.com","password":"Tea-Pass1"' '"email":"spice@example.com","password":"Spice-Pass1"')
    $merchantB = [long]$onboardedB.id
    $tokenB = $shopB
    $script:secrets += @($admin, $tokenA, $tokenB)
    Assert-True ($merchantA -lt $merchantB) "merchants $merchantA (Tea House, 5.00 %) and $merchantB (Spice Market, 7.50 %)"
    Invoke-Expression $readmeCommands.CreateProduct
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $managed = Invoke-Expression $readmeCommands.ManageRead
        if ($managed.stockRow -eq 'CREATED') { break }
        Start-Sleep -Milliseconds 250
    } while ((Get-Date) -lt $deadline)
    Assert-True ($managed.stockRow -eq 'CREATED') "product $productId (Green Tea, 4.50, merchant $merchantA): its stock row is CREATED (limit $TimeoutSeconds s)"
    $teaId = [long]$productId
    $saffronId = New-Product $tokenB 'Saffron' '9.00'
    Invoke-Expression $readmeCommands.AddStock | Out-Null
    Add-Stock $tokenA $teaId 40
    Add-Stock $tokenB $saffronId 20
    Invoke-Expression $readmeCommands.Register | Out-Null
    Invoke-Expression $readmeCommands.BuyerLogin
    $script:secrets += @($buyer)
    Assert-True ($buyer.Length -gt 0) 'buyer@example.com registered and logged in'

    # The coupons, with the README's lines: TEA10 (the tea shop's, 10 %),
    # SPRING10 (the spice shop's, as $merchant), PLATFORM5 (Admin's, FIXED 5.00).
    Invoke-Expression $readmeCommands.Expiry
    $teaCoupon = Invoke-Expression $readmeCommands.TeaCoupon
    Assert-True ($teaCoupon.code -ceq 'TEA10' -and [long]$teaCoupon.merchantId -eq $merchantA -and [long]$teaCoupon.usageCount -eq 0) "TEA10 created by the tea shop (id $($teaCoupon.id)), usageCount 0"
    $merchant = $tokenB
    Invoke-Expression $readmeCommands.MerchantCoupon
    Assert-True ($coupon.code -ceq 'SPRING10' -and [long]$coupon.merchantId -eq $merchantB) "'spring10' stored as SPRING10 for the spice shop (id $($coupon.id))"
    $platform = Invoke-Expression $readmeCommands.PlatformCoupon
    Assert-True ($platform.code -ceq 'PLATFORM5' -and $platform.scope -eq 'PLATFORM' -and $null -eq $platform.merchantId) "PLATFORM5 created by Admin (id $($platform.id)), no merchant"
    # BRIEF10 expires 30 s from now, for (d)'s COUPON_EXPIRED: an expiry in the past is refused at creation.
    $briefExpiry = (Get-Date).ToUniversalTime().AddSeconds(30).ToString('yyyy-MM-ddTHH:mm:ssZ')
    $brief = New-MerchantCoupon $tokenA 'BRIEF10' 'PERCENTAGE' '10' $briefExpiry
    Assert-True ([long](Get-Coupons).totalElements -eq 4) "Admin's list (the README line) shows the 4 coupons"

    Write-Step 'Waiting for order-service''s consumer group'
    Wait-ForStableOrderGroup 'before the first scenario'

    # ---- (a) A merchant coupon on a one-merchant cart ----
    Write-Step '(a) TEA10 sent as ''tea10'' on the tea shop''s cart: 9.00 - 0.90 = 8.10'
    $productId = $teaId
    $shop = $tokenA
    Invoke-Expression $readmeCommands.CouponCart
    $cartA = $cart
    $orderA = Invoke-CheckoutLine $readmeCommands.CouponCheckout $cartA ''
    Assert-True ($orderA.Status -eq 202 -and $orderA.Location -match '^/orders/ORD-[A-Z2-7]{20}$' -and $orderA.Body.status -eq 'PENDING') "the README's coupon checkout answered 202, PENDING, Location $($orderA.Location)"
    $view = Wait-ForOrder $orderA.Location { param($v) $v.status -ne 'PENDING' } 'was decided'
    Assert-True ($view.status -eq 'SUCCEEDED') 'the Admin view says SUCCEEDED'
    $buyerView = Get-Order $orderA.Location 'buyer'
    $shopA = Get-BuyerMerchant $buyerView $merchantA
    Assert-True ($buyerView.couponCode -ceq 'TEA10') 'the buyer view shows couponCode TEA10, normalised (exact case)'
    Assert-True ($buyerView.totalAmount -eq 8.10 -and @($buyerView.merchants).Count -eq 1 -and $shopA.subtotal -eq 9.00 -and $shopA.discount -eq 0.90 -and $shopA.amount -eq 8.10) 'the buyer view: total 8.10, the tea shop subtotal 9.00, discount 0.90, amount 8.10'
    Assert-True (@($view.merchants).Count -eq 1 -and $view.merchants[0].status -eq 'CHARGED' -and $view.merchants[0].amount -eq 8.10) 'the one charge leg is CHARGED for 8.10'
    $stale = Invoke-Checkout @(@{ productId = $teaId; quantity = 2 }) 'tea10' $readmeCard ([decimal]'9.00') 'e2e-a-stale-0001'
    Assert-True ($stale.Status -eq 409 -and $stale.Body.code -eq 'PRICE_CHANGED' -and $stale.Body.total -eq 8.10) 'the old total 9.00 is 409 PRICE_CHANGED whose total is 8.10'
    $eventA = (Get-SucceededEvent $orderA).Value
    $legA = Get-BuyerMerchant $eventA $merchantA
    Assert-True ($eventA.couponCode -ceq 'TEA10' -and $eventA.totalAmount -eq 8.10) 'order.succeeded: couponCode TEA10 (the normalised code, exact case), totalAmount 8.10'
    Assert-True (@($eventA.merchants).Count -eq 1 -and $legA.subtotal -eq 9.00 -and $legA.discount -eq 0.90 -and $legA.amount -eq 8.10 -and $legA.commissionRate -eq 5.00 -and $legA.commission -eq 0.41) 'order.succeeded: the one merchant, subtotal 9.00, discount 0.90, amount 8.10, commission 0.41 (0.405 HALF_UP)'

    # ---- (b) A platform coupon split over two merchants ----
    Write-Step '(b) PLATFORM5 (FIXED 5.00) over 4.50 and 9.00: the leftover cent to the larger remainder'
    $orderB = Invoke-Checkout @(@{ productId = $teaId; quantity = 1 }, @{ productId = $saffronId; quantity = 1 }) 'platform5' $sentinelCard ([decimal]'8.50') 'e2e-b-platform-0001'
    Assert-True ($orderB.Status -eq 202) "checkout answered 202 (order $($orderB.OrderId))"
    $view = Wait-ForOrder $orderB.Location { param($v) $v.status -ne 'PENDING' } 'was decided'
    Assert-True ($view.status -eq 'SUCCEEDED') 'the Admin view says SUCCEEDED'
    $buyerView = Get-Order $orderB.Location 'buyer'
    $shopA = Get-BuyerMerchant $buyerView $merchantA
    $shopB = Get-BuyerMerchant $buyerView $merchantB
    Assert-True ($shopA.discount -eq 1.67 -and $shopB.discount -eq 3.33) 'the discounts are 1.67 (tea shop, remainder 2/3 of a cent) and 3.33 (spice shop, remainder 1/3): 1.66 + 3.33 floored, the leftover cent to the larger remainder'
    Assert-True ($shopA.amount -eq 2.83 -and $shopB.amount -eq 5.67 -and $buyerView.totalAmount -eq 8.50) 'the charges are 2.83 and 5.67, the total 8.50'
    $legSum = [decimal]0
    foreach ($leg in @($view.merchants)) { $legSum += [decimal]$leg.amount }
    Assert-True (@($view.merchants | Where-Object { $_.status -eq 'CHARGED' }).Count -eq 2 -and $legSum -eq 8.50) 'both legs CHARGED, and the leg amounts sum to the total (8.50)'
    $eventB = (Get-SucceededEvent $orderB).Value
    $legA = Get-BuyerMerchant $eventB $merchantA
    $legB = Get-BuyerMerchant $eventB $merchantB
    Assert-True ($eventB.couponCode -ceq 'PLATFORM5' -and @($eventB.merchants).Count -eq 2) 'order.succeeded: couponCode PLATFORM5, both merchants'
    Assert-True ($legA.discount -eq 1.67 -and $legA.amount -eq 2.83 -and $legA.commission -eq 0.14 -and $legB.discount -eq 3.33 -and $legB.amount -eq 5.67 -and $legB.commission -eq 0.43) 'order.succeeded: 1.67 / 2.83 / commission 0.14 and 3.33 / 5.67 / commission 0.43 (0.42525 HALF_UP)'

    # ---- (d) The four refusals ----
    Write-Step '(d) A refused coupon for each of the four reasons'
    $countBefore = Get-BuyerOrderCount
    $teaLine = @(@{ productId = $teaId; quantity = 1 })
    Assert-Refused (Invoke-Checkout $teaLine 'NOSUCH99' $sentinelCard ([decimal]'4.50') 'e2e-d-notfound-0001') 'COUPON_NOT_FOUND' 'NOSUCH99'
    Assert-Refused (Invoke-Checkout $teaLine 'spring10' $sentinelCard ([decimal]'4.50') 'e2e-d-notapplicable-0001') 'COUPON_NOT_APPLICABLE' 'spring10'
    $merchant = $tokenB
    $deactivated = Invoke-Expression $readmeCommands.Deactivate
    Assert-True ($deactivated.code -ceq 'SPRING10' -and $deactivated.active -eq $false) 'the README''s deactivate line: SPRING10 active false'
    Assert-Refused (Invoke-Checkout $teaLine 'spring10' $sentinelCard ([decimal]'4.50') 'e2e-d-inactive-0001') 'COUPON_INACTIVE' 'spring10'
    $deadline = (Get-Date).AddSeconds(60)
    $started = Get-Date
    do {
        $briefNow = Get-Coupon ([long]$brief.id)
        if ($briefNow.expired -eq $true) { break }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $deadline)
    if ($briefNow.expired -ne $true) {
        Stop-Check "Check failed: BRIEF10 was not shown expired within 60 s (it was created to expire 30 s after setup, at $briefExpiry)"
    }
    Write-Pass "BRIEF10 shows expired: true (waited $(Get-Seconds $started) s; it was made to expire 30 s after setup)"
    Assert-Refused (Invoke-Checkout $teaLine 'brief10' $sentinelCard ([decimal]'4.05') 'e2e-d-expired-0001') 'COUPON_EXPIRED' 'brief10'
    Assert-True ((Get-BuyerOrderCount) -eq $countBefore) "nothing stored: the buyer's GET /orders still counts $countBefore"

    # ---- (e) promotion-service stopped, then started ----
    Write-Step '(e) promotion-service stopped: a coupon checkout is 503, nothing is stored'
    Stop-StartedService 'promotion-service' 8086
    $countBefore = Get-BuyerOrderCount
    $outageLines = @(@{ productId = $teaId; quantity = 1 })
    $outageKey = 'e2e-e-outage-0001'
    $outage = Invoke-Checkout $outageLines 'tea10' $sentinelCard ([decimal]'4.05') $outageKey
    Assert-True ($outage.Status -eq 503 -and $outage.Body.code -eq 'PROMOTION_UNAVAILABLE') "key $outageKey with a coupon is 503 PROMOTION_UNAVAILABLE"
    Assert-True ((Get-BuyerOrderCount) -eq $countBefore) "nothing stored: the buyer's GET /orders still counts $countBefore"
    # (a)'s key and body: a replay is answered from the stored order and never calls promotion-service.
    $replayA = Invoke-CheckoutLine $readmeCommands.CouponCheckout $cartA ''
    Assert-True ($replayA.Status -eq 200 -and $replayA.Location -eq $orderA.Location -and $replayA.Body.status -eq 'SUCCEEDED') "(a)'s key still replays as 200 with (a)'s Location while promotion-service is down"
    $noCoupon = Invoke-Checkout $outageLines $null $sentinelCard ([decimal]'4.50') 'e2e-e-nocoupon-0001'
    Assert-True ($noCoupon.Status -eq 202) 'a checkout without a coupon is 202: it never calls promotion-service'
    $view = Wait-ForOrder $noCoupon.Location { param($v) $v.status -ne 'PENDING' } 'was decided'
    Assert-True ($view.status -eq 'SUCCEEDED' -and $null -eq $view.couponCode) 'it SUCCEEDED, with no coupon'

    Write-Step '(e) promotion-service started again: the key that got the 503 now gets 202 and a new order'
    $promotion = Start-WithHealth 'promotion-service' $promotionUrl 'promotion-service-restarted'
    $coupons = Get-Coupons
    if ($Postgres) {
        Assert-True (@($coupons.content | Where-Object { $_.code -ceq 'TEA10' }).Count -eq 1 -and [long]$coupons.totalElements -eq 4) 'on Postgres the 4 coupons survived the restart, TEA10 among them'
    } else {
        # In-memory H2: the restart emptied promotion-service's database, so the
        # coupons are created again first, with the README's TEA10 line.
        Assert-True ([long]$coupons.totalElements -eq 0) 'on H2 the restart emptied promotion-service: Admin''s list is empty'
        $shop = $tokenA
        $teaCoupon = Invoke-Expression $readmeCommands.TeaCoupon
        Assert-True ($teaCoupon.code -ceq 'TEA10') "TEA10 created again (id $($teaCoupon.id)) with the README line"
    }
    $countBefore = Get-BuyerOrderCount
    $retry = Invoke-Checkout $outageLines 'tea10' $sentinelCard ([decimal]'4.05') $outageKey
    Assert-True ($retry.Status -eq 202 -and $retry.Location -ne $orderA.Location) "the same key $outageKey and body now get 202 and a new order ($($retry.Location)): the 503 stored nothing"
    Assert-True ((Get-BuyerOrderCount) -eq $countBefore + 1) "the buyer's GET /orders counts $($countBefore + 1)"
    $view = Wait-ForOrder $retry.Location { param($v) $v.status -ne 'PENDING' } 'was decided'
    Assert-True ($view.status -eq 'SUCCEEDED' -and $view.totalAmount -eq 4.05) 'it SUCCEEDED for 4.05 (TEA10 applied)'

    # ---- (f) The usage count ----
    Write-Step '(f) USE10: counted once for the order that succeeded, not for the one that failed'
    $use = New-MerchantCoupon $tokenA 'USE10' 'PERCENTAGE' '10' $expiry
    $failedOrder = Invoke-Checkout $outageLines 'use10' $declineCard ([decimal]'4.05') 'e2e-f-declined-0001'
    Assert-True ($failedOrder.Status -eq 202) "with the decline card: 202 (order $($failedOrder.OrderId))"
    Wait-ForOrder $failedOrder.Location { param($v) $v.status -eq 'FAILED' } 'is FAILED' | Out-Null
    $failedRecords = Wait-ForRecords @{ $topics.Failed = 1 } "$($failedOrder.OrderId)"
    Assert-True ($failedRecords[$topics.Failed].Count -eq 1) 'its order.failed was published'
    $usedOrder = Invoke-Checkout $outageLines 'use10' $sentinelCard ([decimal]'4.05') 'e2e-f-succeeded-0001'
    Assert-True ($usedOrder.Status -eq 202) "with an approved card: 202 (order $($usedOrder.OrderId))"
    Wait-ForOrder $usedOrder.Location { param($v) $v.status -eq 'SUCCEEDED' } 'SUCCEEDED' | Out-Null
    Wait-ForUsage ([long]$use.id) 'USE10' 1 "order $($usedOrder.OrderId)'s order.succeeded consumed"
    Wait-ForPromotionLag "every order.succeeded so far read, order $($usedOrder.OrderId)'s included"
    Assert-True ([long](Get-Coupon ([long]$use.id)).usageCount -eq 1) "USE10's usageCount is still exactly 1 with the lag at 0: the failed order $($failedOrder.OrderId) was not counted"
    $usedEvent = Get-SucceededEvent $usedOrder
    Assert-True ($usedEvent.Value.couponCode -ceq 'USE10') 'its order.succeeded carries USE10'

    Write-Step '(f) The same order.succeeded produced again, byte for byte: still counted once'
    $duplicate = "$($usedEvent.Record.Key)|$($usedEvent.Record.Value)"
    Send-Records (Get-VariantCommand $readmeCommands.ProduceCharged "--topic $($topics.Charged) " "--topic $($topics.Succeeded) ") @($duplicate) $topics.Succeeded
    $copies = Wait-ForRecords @{ $topics.Succeeded = 2 } "$($usedOrder.OrderId)"
    Assert-True (@($copies[$topics.Succeeded] | Where-Object { $_.Value -ceq $usedEvent.Record.Value }).Count -eq 2) 'order.succeeded now holds the record twice, identical'
    Wait-ForPromotionLag 'the duplicate read'
    Assert-True ([long](Get-Coupon ([long]$use.id)).usageCount -eq 1) "USE10's usageCount is still 1: the same eventId is not counted again"

    # ---- (c) A fully comped order ----
    Write-Step '(c) TEAFREE (FIXED 50.00) on a 4.50 cart: fully comped, nothing charged'
    $free = New-MerchantCoupon $tokenA 'TEAFREE' 'FIXED' '50.00' $expiry
    $comped = Invoke-Checkout $outageLines 'teafree' $compedCard ([decimal]'0') 'e2e-c-comped-0001'
    Assert-True ($comped.Status -eq 202) "expectedTotal 0: 202 (order $($comped.OrderId))"
    $view = Wait-ForOrder $comped.Location { param($v) $v.status -ne 'PENDING' } 'was decided'
    Assert-True ($view.status -eq 'SUCCEEDED' -and $view.totalAmount -eq 0.00) 'the Admin view says SUCCEEDED, totalAmount 0.00'
    Assert-True (@($view.merchants).Count -eq 0 -and @($view.lines | Where-Object { $_.status -eq 'RESERVED' }).Count -eq 1) 'no charge leg; the line RESERVED'
    $buyerView = Get-Order $comped.Location 'buyer'
    $shopA = Get-BuyerMerchant $buyerView $merchantA
    Assert-True ($buyerView.couponCode -ceq 'TEAFREE' -and @($buyerView.merchants).Count -eq 1 -and $shopA.subtotal -eq 4.50 -and $shopA.discount -eq 4.50 -and $shopA.amount -eq 0.00 -and $null -eq $shopA.status) 'the buyer view lists the tea shop: subtotal 4.50, discount 4.50, amount 0.00, no charge status'
    Wait-ForUsage ([long]$free.id) 'TEAFREE' 1 "order $($comped.OrderId)'s order.succeeded consumed: a comped order counts too"
    $chargeRequests = (Read-Topics @($topics.ChargeRequested))[$topics.ChargeRequested]
    Assert-True (@($chargeRequests | Where-Object { $_.Key -eq "$($comped.OrderId)" }).Count -eq 0) "no $($topics.ChargeRequested) record for order $($comped.OrderId) ($(@($chargeRequests).Count) for the other orders)"
    $compedEvent = (Get-SucceededEvent $comped).Value
    $legA = Get-BuyerMerchant $compedEvent $merchantA
    Assert-True ($compedEvent.couponCode -ceq 'TEAFREE' -and $compedEvent.totalAmount -eq 0.00 -and @($compedEvent.merchants).Count -eq 1) 'order.succeeded: couponCode TEAFREE, totalAmount 0.00, the one merchant listed'
    Assert-True ($legA.subtotal -eq 4.50 -and $legA.discount -eq 4.50 -and $legA.amount -eq 0.00 -and $legA.commission -eq 0.00 -and $null -eq $legA.commissionRate -and $null -eq $legA.transactionRef) 'order.succeeded: the tea shop with discount 4.50, amount 0.00, commission 0.00, no rate, no transactionRef'
    if ($Postgres) {
        Assert-True ((Invoke-Psql $readmeCommands.PsqlOrders "select count(*) from outbox_event where message_key = '$($comped.OrderId)' and topic = '$($topics.ChargeRequested)'") -eq '0') 'outbox_event: no charge request row for the comped order'
    }

    # ---- (g) A replay with a differently cased code ----
    Write-Step '(g) (a)''s key with '' Tea10 '': the same request; with another code, a 409'
    $countBefore = Get-BuyerOrderCount
    $productId = $teaId
    Invoke-Expression (Get-VariantCommand $readmeCommands.CouponCart "couponCode = 'tea10'" "couponCode = ' Tea10 '")
    $recased = Invoke-CheckoutLine $readmeCommands.CouponCheckout $cart ''
    Assert-True ($recased.Status -eq 200 -and $recased.Location -eq $orderA.Location -and $recased.Body.status -eq 'SUCCEEDED') "' Tea10 ' with (a)'s key answers 200 with (a)'s Location: the fingerprint takes the normalised code"
    Invoke-Expression (Get-VariantCommand $readmeCommands.CouponCart "couponCode = 'tea10'" "couponCode = 'platform5'")
    $reused = Invoke-CheckoutLine $readmeCommands.CouponCheckout $cart ''
    Assert-True ($reused.Status -eq 409 -and $reused.Body.code -eq 'IDEMPOTENCY_KEY_REUSED') "another code with (a)'s key is 409 IDEMPOTENCY_KEY_REUSED"
    Assert-True ((Get-BuyerOrderCount) -eq $countBefore) "nothing stored: the buyer's GET /orders still counts $countBefore"

    # ---- Last ----
    Write-Step 'Checking the dead-letter topic, the lag, the topics and the stored values'
    $existing = Get-TopicNames
    if ($existing -contains $promotionDlt) {
        $dead = (Read-Topics @($promotionDlt))[$promotionDlt]
        Assert-True (@($dead).Count -eq 0) "$promotionDlt exists and is empty"
    } else {
        Write-Pass "$promotionDlt does not exist: nothing was dead-lettered"
    }
    Wait-ForPromotionLag 'at the end of the run'
    Assert-True ((Get-BuyerOrderCount) -eq ($script:nextOrderId - 1)) "the buyer's GET /orders lists the $($script:nextOrderId - 1) orders that got a 202"
    $dumped = @($existing | Where-Object { $_ -notlike '__*' })
    $all = Read-Topics $dumped
    $recordCount = 0
    $hits = @()
    foreach ($topic in $dumped) {
        $recordCount += @($all[$topic]).Count
        if (@($all[$topic] | Where-Object { $_.Value.Contains($compedCard) -or $_.Key.Contains($compedCard) }).Count -gt 0) {
            $hits += $topic
        }
    }
    Assert-True ($hits.Count -eq 0) "(c) the comped order's card number is in none of the $recordCount records of the $($dumped.Count) topics"
    if ($Postgres) {
        Assert-True ((Invoke-Psql $readmeCommands.PsqlOrders "select count(*) from outbox_event where status = 'PENDING'") -eq '0') 'no outbox row of orders is PENDING'
        foreach ($database in @('orders', 'promotion')) {
            $dump = New-LogFile "pg_dump-$database.sql"
            if ((Invoke-Quietly "$compose exec -T postgres pg_dump -U $database $database" $dump) -ne 0) {
                Stop-Check "pg_dump of $database failed; see $dump"
            }
            $text = [System.IO.File]::ReadAllText($dump)
            Remove-Item $dump
            $found = @($cardsUsed | Where-Object { $text.Contains($_) })
            Assert-True ($found.Count -eq 0) "no stored value of $database holds one of the $($cardsUsed.Count) card numbers used (pg_dump searched)"
        }
    }

    Write-Step 'Checking the service logs'
    # Stopped first, so each log is complete; read shared in case a handle lingers.
    foreach ($service in @(@('order-service', 8085), @('promotion-service', 8086), @('payment-service', 8084), @('inventory-service', 8083), @('catalog-service', 8081), @('merchant-service', 8082), @('identity-service', 8080))) {
        Stop-StartedService $service[0] $service[1]
    }
    $logs = @(Get-ChildItem $logDir -Filter '*-service*.log')
    $text = ($logs | ForEach-Object { Read-Shared $_.FullName }) -join "`n"
    $found = @($cardsUsed | Where-Object { $text.Contains($_) })
    Assert-True ($found.Count -eq 0) "no line of the $($logs.Count) service log files holds one of the $($cardsUsed.Count) card numbers used"
    $leaked = @($script:secrets | Where-Object { $text.Contains($_) })
    Assert-True ($leaked.Count -eq 0) 'none holds the internal key, the fingerprint key, a database password or a bearer token of this run'
}

$exitCode = 0
Push-Location $repoRoot
try {
    Invoke-Check
    Close-Step
    Write-Host ''
    Write-Host 'Step times:'
    foreach ($step in $script:steps) {
        Write-Host ('    {0,6} s  {1}' -f $step.Seconds, $step.Name)
    }
    Write-Host 'PASSED: every check passed.'
} catch [E2eFailure] {
    $exitCode = $_.Exception.ExitCode
    Close-Step
    Write-Host ''
    Write-Host "FAILED: $($_.Exception.Message)"
} catch {
    $exitCode = 1
    Close-Step
    Write-Host ''
    Write-Host "FAILED: unexpected error: $($_.Exception.Message) (line $($_.InvocationInfo.ScriptLineNumber))"
} finally {
    if (($script:startedProcesses.Count -gt 0) -or $script:composeStarted) {
        Write-Step 'Stopping what this script started'
        Stop-Everything
        Close-Step
    }
    Pop-Location
    Write-Host "Run time: $([math]::Round(((Get-Date) - $script:runStarted).TotalSeconds)) s (exit code $exitCode)."
}
exit $exitCode
