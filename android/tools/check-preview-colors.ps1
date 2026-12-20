param([string]$TestFolder="$PSScriptRoot/../deliverables/v0.2.0/test")
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Drawing
function Get-Luminance([Drawing.Color]$Color){
    $c = foreach($value in @($Color.R,$Color.G,$Color.B)){
        $n = $value/255.0
        if($n -le .04045){$n/12.92}else{[Math]::Pow((($n+.055)/1.055),2.4)}
    }
    return .2126*$c[0]+.7152*$c[1]+.0722*$c[2]
}
$checks=@(
    @("heading",30,1656,253,1728),
    @("distance",30,1747,210,1830),
    @("ascent",521,1747,604,1830),
    @("descent",905,1747,993,1830),
    @("labels",30,1842,197,1898),
    @("delta",715,1656,1050,1728),
    @("apply",670,2200,960,2300)
)
foreach ($set in @(@('preview-02','f3f7f8','161b20','b7c1c9','76ebbd','08291f'),@('third-preview','132e29','fcfdfa','506560','007556','ffffff'))){
    $png=[Drawing.Bitmap]::new((Resolve-Path -LiteralPath "$TestFolder/$($set[0]).png").Path)
    try{
        if($png.Width -ne 1080 -or $png.Height -ne 2400){throw 'Use the 1080 x 2400 emulator captures'}
        foreach($check in $checks){
            $ink = switch($check[0]){'delta'{$set[4]};'labels'{$set[3]};'apply'{$set[5]};default{$set[1]}}
            $bg = if($check[0] -eq 'apply'){$set[4]}else{$set[2]}
            $a=[Drawing.ColorTranslator]::FromHtml("#$ink")
            $b=[Drawing.ColorTranslator]::FromHtml("#$bg")
            $l1=Get-Luminance $a
            $l2=Get-Luminance $b
            $contrast=([math]::Max($l1,$l2)+.05)/([math]::Min($l1,$l2)+.05)
            $counts=@{($a.ToArgb())=0;($b.ToArgb())=0}
            for($y=$check[2];$y -lt $check[4];$y++){
                for($x=$check[1];$x -lt $check[3];$x++){
                    $rgb=$png.GetPixel($x,$y).ToArgb()
                    if($counts.ContainsKey($rgb)){$counts[$rgb]++}
                }
            }
            $solid=$counts[$a.ToArgb()]
            "$($set[0]) $($check[0]) #$ink on #$bg  contrast $([math]::Round($contrast,2)):1  inkPixels=$solid"
            if($solid -lt 20 -or $counts[$b.ToArgb()] -lt 150 -or $contrast -lt 4.5){throw 'Check preview text contrast'}
        }
    } finally { $png.Dispose() }
}
