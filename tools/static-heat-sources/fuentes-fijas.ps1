# Busca las fuentes de calor fijas de Cantabria en los datos SP de NASA FIRMS.
#
# Descarga un año de datos de calidad estándar (SP) de los satélites VIIRS para el
# rectángulo de Cantabria, se queda con los focos que la NASA marca como type=2
# ("other static land source": industrias, antorchas de gas...) y los agrupa en
# puntos. El detector usará esos puntos como lista de exclusión.
#
# La clave se lee de la variable de entorno FIRMS_MAP_KEY y no se escribe en
# ningún fichero ni en la consola.
#
# Uso (PowerShell, desde esta carpeta):
#   .\fuentes-fijas.ps1
#
# Salida, en esta misma carpeta:
#   fuentes-fijas-focos.csv   cada foco type=2
#   fuentes-fijas-grupos.csv  los focos agrupados, con centro y radio propuesto
#   fuentes-fijas-resumen.txt recuento por satélite y tipo

$ErrorActionPreference = 'Stop'

$Key = $env:FIRMS_MAP_KEY
if ([string]::IsNullOrWhiteSpace($Key)) {
    Write-Host 'Falta la variable de entorno FIRMS_MAP_KEY.' -ForegroundColor Red
    exit 1
}

$BaseUrl     = 'https://firms.modaps.eosdis.nasa.gov/api'
$Area        = '-4.95,42.65,-3.05,43.60'
$Days        = 365
$GroupMeters = 1000   # focos a menos de esta distancia del centro de un grupo se unen a él
$PixelMeters = 375    # margen por el tamaño del píxel VIIRS
$Inv         = [Globalization.CultureInfo]::InvariantCulture
$Out         = $PSScriptRoot

function Hide-Key([string] $text) {
    if ($null -eq $text) { return '' }
    return $text.Replace($Key, '***')
}

function Get-Firms([string] $path) {
    try {
        $response = Invoke-WebRequest -Uri "$BaseUrl/$path" -UseBasicParsing -TimeoutSec 120
        return [string] $response.Content
    } catch {
        throw (Hide-Key $_.Exception.Message)
    }
}

function Get-Meters([double] $lat1, [double] $lon1, [double] $lat2, [double] $lon2) {
    $r = 6371008.8
    $dLat = ($lat2 - $lat1) * [Math]::PI / 180
    $dLon = ($lon2 - $lon1) * [Math]::PI / 180
    $a = [Math]::Pow([Math]::Sin($dLat / 2), 2) +
         [Math]::Cos($lat1 * [Math]::PI / 180) * [Math]::Cos($lat2 * [Math]::PI / 180) *
         [Math]::Pow([Math]::Sin($dLon / 2), 2)
    return 2 * $r * [Math]::Asin([Math]::Sqrt($a))
}

function Format-Number([double] $value, [string] $format) {
    return $value.ToString($format, $Inv)
}

# 1. Qué datos SP de VIIRS hay y hasta qué fecha
Write-Host 'Consultando la disponibilidad de datos...'
$availability = Get-Firms "data_availability/csv/$Key/all" | ConvertFrom-Csv
$datasets = $availability | Where-Object { $_.data_id -like 'VIIRS_*_SP' }
if (-not $datasets) {
    Write-Host 'FIRMS no devuelve ningún dataset VIIRS SP.' -ForegroundColor Red
    exit 1
}

$hotspots = New-Object System.Collections.Generic.List[object]
$summary  = New-Object System.Collections.Generic.List[string]

# 2. Un año por satélite, en bloques de 5 días (el máximo de la API)
foreach ($dataset in $datasets) {
    $id      = $dataset.data_id
    $end     = [datetime]::ParseExact($dataset.max_date, 'yyyy-MM-dd', $Inv)
    $min     = [datetime]::ParseExact($dataset.min_date, 'yyyy-MM-dd', $Inv)
    $start   = $end.AddDays(-($Days - 1))
    if ($start -lt $min) { $start = $min }

    Write-Host ("{0}: {1:yyyy-MM-dd} a {2:yyyy-MM-dd}" -f $id, $start, $end)

    $types  = @{}
    $rows   = 0
    $errors = 0
    $day    = $start
    while ($day -le $end) {
        $chunk = [Math]::Min(5, ($end - $day).Days + 1)
        $date  = $day.ToString('yyyy-MM-dd', $Inv)
        try {
            $csv = Get-Firms "area/csv/$Key/$id/$Area/$chunk/$date"
            if (-not $csv.StartsWith('latitude')) {
                throw ('respuesta inesperada: ' + (Hide-Key ($csv.Substring(0, [Math]::Min(80, $csv.Length)))))
            }
            foreach ($row in ($csv | ConvertFrom-Csv)) {
                $rows++
                $type = [string] $row.type
                if ($types.ContainsKey($type)) { $types[$type]++ } else { $types[$type] = 1 }
                if ($type -eq '2') {
                    $hotspots.Add([pscustomobject]@{
                        dataset    = $id
                        latitude   = [double]::Parse($row.latitude, $Inv)
                        longitude  = [double]::Parse($row.longitude, $Inv)
                        acq_date   = $row.acq_date
                        acq_time   = $row.acq_time
                        daynight   = $row.daynight
                        confidence = $row.confidence
                        frp        = $row.frp
                    })
                }
            }
        } catch {
            $errors++
            Write-Host ("  {0} ({1} días): {2}" -f $date, $chunk, (Hide-Key $_.Exception.Message)) -ForegroundColor Yellow
        }
        $day = $day.AddDays($chunk)
        Start-Sleep -Milliseconds 300
    }

    $byType = ($types.Keys | Sort-Object | ForEach-Object { "type $_ = $($types[$_])" }) -join ', '
    $line = "{0}: {1} focos ({2}); consultas con error: {3}" -f $id, $rows, $byType, $errors
    Write-Host "  $line"
    $summary.Add($line)
}

# 3. Agrupar los focos type=2: cada foco se une al grupo cuyo centro está a menos
#    de $GroupMeters, o abre uno nuevo
$groups = New-Object System.Collections.Generic.List[object]
foreach ($h in $hotspots) {
    $target = $null
    foreach ($g in $groups) {
        if ((Get-Meters $h.latitude $h.longitude $g.lat $g.lon) -le $GroupMeters) { $target = $g; break }
    }
    if ($null -eq $target) {
        $target = [pscustomobject]@{ lat = $h.latitude; lon = $h.longitude; points = New-Object System.Collections.Generic.List[object] }
        $groups.Add($target)
    }
    $target.points.Add($h)
    $target.lat = ($target.points | Measure-Object -Property latitude -Average).Average
    $target.lon = ($target.points | Measure-Object -Property longitude -Average).Average
}

$result = foreach ($g in $groups) {
    $maxMeters = 0
    foreach ($p in $g.points) {
        $d = Get-Meters $g.lat $g.lon $p.latitude $p.longitude
        if ($d -gt $maxMeters) { $maxMeters = $d }
    }
    $dates  = $g.points | ForEach-Object { $_.acq_date } | Sort-Object -Unique
    $radius = [Math]::Max(500, [Math]::Ceiling(($maxMeters + $PixelMeters) / 100) * 100)
    [pscustomobject]@{
        latitude          = Format-Number $g.lat '0.00000'
        longitude         = Format-Number $g.lon '0.00000'
        detections        = $g.points.Count
        days              = @($dates).Count
        first_date        = @($dates)[0]
        last_date         = @($dates)[-1]
        night_detections  = @($g.points | Where-Object { $_.daynight -eq 'N' }).Count
        max_distance_m    = [int] [Math]::Round($maxMeters)
        proposed_radius_m = [int] $radius
    }
}
$result = $result | Sort-Object -Property detections -Descending

$hotspots | ForEach-Object {
    [pscustomobject]@{
        dataset    = $_.dataset
        latitude   = Format-Number $_.latitude '0.00000'
        longitude  = Format-Number $_.longitude '0.00000'
        acq_date   = $_.acq_date
        acq_time   = $_.acq_time
        daynight   = $_.daynight
        confidence = $_.confidence
        frp        = $_.frp
    }
} | Export-Csv -Path (Join-Path $Out 'fuentes-fijas-focos.csv') -NoTypeInformation -Encoding UTF8

$result | Export-Csv -Path (Join-Path $Out 'fuentes-fijas-grupos.csv') -NoTypeInformation -Encoding UTF8

$summary.Add("Focos type=2: $($hotspots.Count); grupos: $(@($result).Count)")
$summary | Set-Content -Path (Join-Path $Out 'fuentes-fijas-resumen.txt') -Encoding UTF8

Write-Host ''
Write-Host "Focos type=2: $($hotspots.Count); grupos: $(@($result).Count)" -ForegroundColor Green
$result | Format-Table -AutoSize
