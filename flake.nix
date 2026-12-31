{
  description = "Vehicoule development environment";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixpkgs-unstable";

  outputs = { nixpkgs, ... }:
    let
      system = "aarch64-darwin";
      pkgs = nixpkgs.legacyPackages.${system};
      jdk = pkgs.temurin-bin-25;

      # libmpv and its libraries without any GPL code, so the app can ship them.
      harfbuzz-minimal = (pkgs.harfbuzz.override {
        withIntrospection = false;
        withGraphite2 = false;
      }).overrideAttrs (old: {
        pname = "harfbuzz-minimal";
        mesonFlags = old.mesonFlags ++ [
          (pkgs.lib.mesonEnable "glib" false)
          (pkgs.lib.mesonEnable "gobject" false)
        ];
        buildInputs = [ pkgs.freetype ];
        doCheck = false;
      });

      libass-lgpl = pkgs.libass.override {
        harfbuzz = harfbuzz-minimal;
        fontconfigSupport = false;
      };

      libplacebo-lgpl = (pkgs.libplacebo.override {
        vulkanSupport = false;
      }).overrideAttrs (old: {
        pname = "libplacebo-lgpl";
        buildInputs = builtins.filter (p: (p.pname or "") != "shaderc") old.buildInputs;
        mesonFlags = old.mesonFlags ++ [
          (pkgs.lib.mesonEnable "vulkan" false)
          (pkgs.lib.mesonEnable "shaderc" false)
        ];
      });

      ffmpeg-lgpl = (pkgs.ffmpeg-headless.override {
        withGPL = false;
        withVersion3 = false;
        withGPLv3 = false;
        withUnfree = false;
        withAom = false;
        withAss = false;
        withBluray = false;
        withFontconfig = false;
        withFreetype = false;
        withFribidi = false;
        withGnutls = false;
        withHarfbuzz = false;
        withMp3lame = false;
        withOpenapv = false;
        withOpencl = false;
        withOpenjpeg = false;
        withOpenmpt = false;
        withRist = false;
        withSpeex = false;
        withSrt = false;
        withSsh = false;
        withSvtav1 = false;
        withTheora = false;
        withVorbis = false;
        withVpx = false;
        withWebp = false;
        withXml2 = false;
        withZvbi = false;
        buildFfmpeg = false;
        buildFfprobe = false;
        withHtmlDoc = false;
        withManPages = false;
        withPodDoc = false;
        withTxtDoc = false;
      }).overrideAttrs (old: {
        pname = "ffmpeg-lgpl";
        configureFlags = old.configureFlags ++ [
          "--enable-securetransport"
        ];
        postConfigure = (old.postConfigure or "") + "\n" + ''
          sed -i -E 's|/nix/store/[a-z0-9]{32}-|<nix>/|g' config.h
        '';
      });

      libmpv-lgpl = (pkgs.mpv-unwrapped.override {
        ffmpeg = ffmpeg-lgpl;
        libass = libass-lgpl;
        libplacebo = libplacebo-lgpl;
        archiveSupport = false;
        bluraySupport = false;
        cacaSupport = false;
        cddaSupport = false;
        curlSupport = false;
        dvdnavSupport = false;
        javascriptSupport = false;
        openalSupport = false;
        rubberbandSupport = false;
        cmsSupport = true;
        vulkanSupport = false;
        zimgSupport = true;
      }).overrideAttrs (old: {
        pname = "libmpv-lgpl";
        outputs = [ "out" "dev" ];
        patches = (old.patches or [ ]) ++ [
          ./nix/patches/mpv-0.42-cocoa-without-swift.patch
          ./nix/patches/mpv-0.42-drop-unwanted-prefetch.patch
        ];
        buildInputs = builtins.filter (p:
          let name = p.pname or p.name or "";
          in !(pkgs.lib.hasPrefix "bash" name
            || pkgs.lib.hasPrefix "lua" name
            || pkgs.lib.hasPrefix "python3" name
            || pkgs.lib.hasPrefix "shaderc" name)
        ) old.buildInputs;
        nativeBuildInputs = (builtins.filter (p:
          let name = p.pname or p.name or "";
          in !(pkgs.lib.hasPrefix "swift" name
            || pkgs.lib.hasPrefix "docutils" name
            || pkgs.lib.hasPrefix "make-binary-wrapper" name)
        ) old.nativeBuildInputs) ++ [ pkgs.python3 ];
        mesonFlags = [
          (pkgs.lib.mesonOption "default_library" "shared")
          (pkgs.lib.mesonOption "sysconfdir" "/etc")
          (pkgs.lib.mesonBool "gpl" false)
          (pkgs.lib.mesonBool "libmpv" true)
          (pkgs.lib.mesonBool "cplayer" false)
          (pkgs.lib.mesonEnable "lua" false)
          (pkgs.lib.mesonEnable "javascript" false)
          (pkgs.lib.mesonEnable "manpage-build" false)
          (pkgs.lib.mesonEnable "libcurl" false)
          (pkgs.lib.mesonEnable "cdda" false)
          (pkgs.lib.mesonEnable "dvbin" false)
          (pkgs.lib.mesonEnable "dvdnav" false)
          (pkgs.lib.mesonEnable "openal" false)
          (pkgs.lib.mesonEnable "sdl2-audio" false)
          (pkgs.lib.mesonEnable "sdl2-gamepad" false)
          (pkgs.lib.mesonEnable "sdl2-video" false)
          (pkgs.lib.mesonEnable "swift-build" false)
          (pkgs.lib.mesonEnable "vulkan" false)
          (pkgs.lib.mesonEnable "shaderc" false)
          (pkgs.lib.mesonEnable "cocoa" true)
          (pkgs.lib.mesonEnable "gl-cocoa" true)
          (pkgs.lib.mesonEnable "videotoolbox-gl" true)
        ];
        postBuild = "";
        postInstall = ''
          if nm -m $out/lib/libmpv.2.dylib | grep "dynamically looked up"; then
            echo "libmpv has unresolved symbols" >&2; exit 1
          fi
        '';
        doInstallCheck = false;
        meta = old.meta // {
          description = "LGPLv2.1+ build of libmpv (no cplayer, no GPL/nonfree codecs or filters, minimal macOS closure)";
          license = pkgs.lib.licenses.lgpl21Plus;
        };
      });

      # libmpv and all it needs in one folder, each finding the others next to itself: what the app
      # ships, and what the tests play through.
      libmpv-bundle = pkgs.runCommand "libmpv-bundle" {
        nativeBuildInputs = [ pkgs.cctools pkgs.darwin.sigtool ];
      } ''
        mkdir $out
        needs() { otool -L "$1" | sed -n '2,$s|^[[:space:]]*\(/nix/store/[^ ]*\) (.*|\1|p'; }
        take() {
          local name=$(basename "$1")
          [ -e "$out/$name" ] && return
          cp -L "$1" "$out/$name"
          for lib in $(needs "$1"); do take "$lib"; done
        }
        take ${libmpv-lgpl}/lib/libmpv.2.dylib
        chmod u+w $out/*
        for file in $out/*; do
          for lib in $(needs "$file"); do
            install_name_tool -change "$lib" "@loader_path/$(basename "$lib")" "$file"
          done
          install_name_tool -id "@loader_path/$(basename "$file")" "$file"
          codesign -f -s - "$file"
          if [ -n "$(needs "$file")" ]; then exit 1; fi
        done
      '';

      # The native app links against it, and must then look for the one of macOS.
      zlib-of-macos = pkgs.runCommand "zlib-of-macos" {
        nativeBuildInputs = [ pkgs.cctools pkgs.darwin.sigtool ];
      } ''
        mkdir -p $out/lib
        cp -L ${pkgs.zlib}/lib/libz.dylib $out/lib/libz.dylib
        chmod u+w $out/lib/libz.dylib
        install_name_tool -id /usr/lib/libz.1.dylib $out/lib/libz.dylib
        codesign -f -s - $out/lib/libz.dylib
      '';
    in
    {
      packages.${system} = { inherit libmpv-bundle; };

      devShells.${system}.default = pkgs.mkShell {
        # SDK 27 gives native window chrome on current macOS. native-image links against zlib.
        buildInputs = [ pkgs.apple-sdk_27 zlib-of-macos ];
        packages = [
          jdk
          # Nucleus calls vtool for `run`. Only that tool: all of cctools would replace the linker.
          (pkgs.linkFarm "vtool" [ { name = "bin/vtool"; path = "${pkgs.cctools}/bin/vtool"; } ])
        ];
        JAVA_HOME = jdk.home;
        GRAALVM_HOME = pkgs.graalvmPackages.graalvm-ce.home;
        LIBMPV_LGPL_DIR = libmpv-bundle;
      };
    };
}
