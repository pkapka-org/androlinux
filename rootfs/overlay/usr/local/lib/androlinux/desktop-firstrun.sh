#!/bin/sh
# One-time desktop layout for the user, run by androlinux-desktop before Xfce starts:
#  - one dock at the bottom (menu, app launchers, open windows, clock), Debian style;
#  - the Desktop folder shown as icons on the screen, plus Home, the file system and Trash;
#  - no screen lock or blanking (Android handles the screen).
# Delete ~/.config/androlinux/desktop-layout.done to get this layout back.
set -eu
H=${HOME:-/root}
MARK="$H/.config/androlinux/desktop-layout.done"
[ -f "$MARK" ] && exit 0

XF="$H/.config/xfce4/xfconf/xfce-perchannel-xml"
mkdir -p "$XF" "$H/Desktop" "$H/Documents" "$H/Projects" "$(dirname "$MARK")"

# Launchers on the desktop: copies of the apps' own .desktop files, marked executable
# (Xfce only runs desktop launchers that are executable).
for app in xfce4-terminal thunar org.thonny.Thonny org.xfce.mousepad; do
  src=/usr/share/applications/$app.desktop
  [ -f "$src" ] || continue
  cp "$src" "$H/Desktop/$app.desktop"
  chmod 755 "$H/Desktop/$app.desktop"
done
cat > "$H/Desktop/README.txt" <<'EOF'
Welcome to your AndroLinux desktop!

Anything you put in the Desktop folder shows up here.

Touch controls (change them in the terminal with: sudo hoodfit input help)
  tap ............. left click          swipe right ...... right click
  swipe left ...... left click          long press ....... hold and drag
  two-finger tap .. right click         two-finger drag .. scroll
  swipe up ........ keyboard            pinch ............ zoom
EOF

cat > "$XF/xfce4-desktop.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<channel name="xfce4-desktop" version="1.0">
  <property name="backdrop" type="empty">
    <property name="screen0" type="empty">
      <property name="monitorVNC-0" type="empty">
        <property name="workspace0" type="empty">
          <property name="color-style" type="int" value="0"/>
          <property name="image-style" type="int" value="0"/>
          <property name="rgba1" type="array">
            <value type="double" value="0.11"/>
            <value type="double" value="0.20"/>
            <value type="double" value="0.27"/>
            <value type="double" value="1"/>
          </property>
        </property>
      </property>
    </property>
  </property>
  <property name="desktop-icons" type="empty">
    <property name="style" type="int" value="2"/>
    <property name="icon-size" type="uint" value="48"/>
    <property name="single-click" type="bool" value="false"/>
    <property name="file-icons" type="empty">
      <property name="show-home" type="bool" value="true"/>
      <property name="show-filesystem" type="bool" value="true"/>
      <property name="show-trash" type="bool" value="true"/>
      <property name="show-removable" type="bool" value="true"/>
    </property>
  </property>
</channel>
EOF

cat > "$XF/xfce4-panel.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<channel name="xfce4-panel" version="1.0">
  <property name="configver" type="int" value="2"/>
  <property name="panels" type="array">
    <value type="int" value="1"/>
    <property name="dark-mode" type="bool" value="true"/>
    <property name="panel-1" type="empty">
      <property name="position" type="string" value="p=10;x=0;y=0"/>
      <property name="length" type="uint" value="100"/>
      <property name="position-locked" type="bool" value="true"/>
      <property name="size" type="uint" value="44"/>
      <property name="icon-size" type="uint" value="0"/>
      <property name="plugin-ids" type="array">
        <value type="int" value="1"/>
        <value type="int" value="2"/>
        <value type="int" value="3"/>
        <value type="int" value="4"/>
        <value type="int" value="5"/>
        <value type="int" value="6"/>
        <value type="int" value="7"/>
        <value type="int" value="8"/>
        <value type="int" value="9"/>
        <value type="int" value="10"/>
      </property>
    </property>
  </property>
  <property name="plugins" type="empty">
    <property name="plugin-1" type="string" value="applicationsmenu"/>
    <property name="plugin-2" type="string" value="separator"/>
    <property name="plugin-3" type="string" value="launcher">
      <property name="items" type="array"><value type="string" value="xfce4-terminal.desktop"/></property>
    </property>
    <property name="plugin-4" type="string" value="launcher">
      <property name="items" type="array"><value type="string" value="thunar.desktop"/></property>
    </property>
    <property name="plugin-5" type="string" value="launcher">
      <property name="items" type="array"><value type="string" value="org.thonny.Thonny.desktop"/></property>
    </property>
    <property name="plugin-6" type="string" value="launcher">
      <property name="items" type="array"><value type="string" value="org.xfce.mousepad.desktop"/></property>
    </property>
    <property name="plugin-7" type="string" value="separator"/>
    <property name="plugin-8" type="string" value="tasklist">
      <property name="grouping" type="uint" value="1"/>
      <property name="show-labels" type="bool" value="false"/>
    </property>
    <property name="plugin-9" type="string" value="separator">
      <property name="expand" type="bool" value="true"/>
      <property name="style" type="uint" value="0"/>
    </property>
    <property name="plugin-10" type="string" value="clock"/>
  </property>
</channel>
EOF

# No screen saver, lock screen or power manager: Android already does that.
cat > "$XF/xfce4-session.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<channel name="xfce4-session" version="1.0">
  <property name="general" type="empty">
    <property name="SaveOnExit" type="bool" value="false"/>
    <property name="LockCommand" type="string" value=""/>
  </property>
  <property name="startup" type="empty">
    <property name="screensaver" type="empty">
      <property name="enabled" type="bool" value="false"/>
    </property>
  </property>
</channel>
EOF
mkdir -p "$H/.config/autostart"
for a in xfce4-screensaver xfce4-power-manager light-locker xscreensaver; do
  printf '[Desktop Entry]\nHidden=true\n' > "$H/.config/autostart/$a.desktop"
done

touch "$MARK"
