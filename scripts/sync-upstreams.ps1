# Sync helper: fetch the three upstreams and show what is new.
# It never touches the working tree; merge or cherry-pick by hand.
param(
    [ValidateSet("all", "acplus", "aerial", "planyourtv")]
    [string]$Upstream = "all",
    [switch]$NoFetch
)

$ErrorActionPreference = "Stop"
$git = if (Test-Path "C:\Users\Administrator\tools\git\cmd\git.exe") { "C:\Users\Administrator\tools\git\cmd\git.exe" } else { "git" }
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    $remotes = [ordered]@{
        acplus    = @{ remote = "upstream-acplus";    branch = "main"; label = "AC-Plus-TV (base)" }
        aerial    = @{ remote = "upstream-aerial";    branch = "main"; label = "Aerial (upstream base)" }
        planyourtv = @{ remote = "upstream-planyourtv"; branch = "main"; label = "PlanYourTV (kids/policy/quiz)" }
    }
    $names = if ($Upstream -eq "all") { $remotes.Keys } else { @($Upstream) }

    foreach ($name in $names) {
        $cfg = $remotes[$name]
        $ref = "$($cfg.remote)/$($cfg.branch)"
        Write-Host ""
        Write-Host "==== $($cfg.label) [$ref] ====" -ForegroundColor Cyan
        if (-not $NoFetch) {
            & $git fetch $cfg.remote --prune
            if ($LASTEXITCODE -ne 0) { Write-Warning "fetch failed for $($cfg.remote)"; continue }
        }
        $commits = & $git log --oneline --no-decorate "HEAD..$ref" -n 30
        if ($LASTEXITCODE -ne 0) { Write-Warning "cannot compare with $ref (does the remote branch exist?)"; continue }
        if (-not $commits) {
            Write-Host "  no new commits."
        } else {
            $count = (& $git rev-list --count "HEAD..$ref")
            Write-Host "  $count new commit(s) on $ref (showing newest 30):"
            $commits | ForEach-Object { Write-Host "    $_" }
            Write-Host ""
            Write-Host "  changed files (HEAD...$ref):"
            & $git diff --stat "HEAD...$ref"
        }
    }

    Write-Host ""
    Write-Host "Next steps: see docs/UPSTREAM-SYNC.md." -ForegroundColor Green
    Write-Host "  git checkout -b sync/<upstream>-<date>"
    Write-Host "  git merge --no-commit <ref>        # or cherry-pick individual commits"
    Write-Host "  # resolve conflicts in favour of XH-TV branding / local-only defaults"
    Write-Host "  ./gradlew :app:compileStandardDebugKotlin && ./gradlew assembleDebug"
}
finally {
    Pop-Location
}
