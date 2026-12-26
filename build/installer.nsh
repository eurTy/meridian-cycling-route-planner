!macro customInstall
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync TCP"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync UDP"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync TCP Any"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync UDP Any"'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="Meridian Sync TCP Any" dir=in action=allow protocol=TCP localport=48443-48447 profile=any'
  nsExec::ExecToLog 'netsh advfirewall firewall add rule name="Meridian Sync UDP Any" dir=in action=allow protocol=UDP localport=48450 profile=any'
!macroend

!macro customUnInstall
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync TCP"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync UDP"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync TCP Any"'
  nsExec::ExecToLog 'netsh advfirewall firewall delete rule name="Meridian Sync UDP Any"'
!macroend
