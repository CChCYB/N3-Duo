# Requires the loopback-only PC build. This test sends no traffic.
param([string]$Tools=(Join-Path $PSScriptRoot '..\..\.n3duo-build'))
$ErrorActionPreference='Stop'
$file=Join-Path $Tools 'testout\N3Cast.exe'
$asm=[Reflection.Assembly]::Load([IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $file).Path))
$pick=$asm.GetType('N3Duo.Program').GetMethod('PickRegistered',[Reflection.BindingFlags]'Static,NonPublic')
function Assert-N3Selection([string]$Records,[bool]$ForPlayback,[string]$Expected,[string]$Name=''){
    $parameters=[object[]]@($Records,$ForPlayback,'')
    $found=$pick.Invoke($null,$parameters)
    if($found -cne $Expected -or $parameters[2] -cne $Name){throw 'Unexpected projector selection'}
}
$endpoint='http://127.0.0.1:32100/description.xml'
$one="JMGO-N3-TEST|$endpoint"
$two='JMGO-N3-OTHER|http://127.0.0.1:32101/description.xml'
Assert-N3Selection $one $true $endpoint 'JMGO-N3-TEST'
Assert-N3Selection "JMGO-N3|$endpoint" $false '127.0.0.1' 'JMGO-N3'
Assert-N3Selection ($one+[Environment]::NewLine+$one) $true $endpoint 'JMGO-N3-TEST'
Assert-N3Selection "JMGO-N30|$endpoint" $true ''
Assert-N3Selection "different|$endpoint" $true ''
Assert-N3Selection 'JMGO-N3|http://localhost/desc' $true ''
Assert-N3Selection 'JMGO-N3|https://127.0.0.1/desc' $true ''
Assert-N3Selection 'JMGO-N3|http://127.0.0.1/desc#other' $true ''
Assert-N3Selection ($one+[Environment]::NewLine+$two) $false ''
$ambiguous=$false
try{Assert-N3Selection ($one+[Environment]::NewLine+$two) $true ''}
catch [System.Management.Automation.MethodInvocationException]{
    if($_.Exception.GetBaseException().GetType().Name -ne 'DisplayError'){throw}
    $ambiguous=$true
}
if(!$ambiguous){throw 'Ambiguous playback target was accepted'}
Write-Output 'PASS Windows N3 selection, duplicates, invalid locations and ambiguous targets'
