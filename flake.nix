{
  description = "Vehicoule development environment";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixpkgs-unstable";

  outputs = { nixpkgs, ... }:
    let
      system = "aarch64-darwin";
      pkgs = nixpkgs.legacyPackages.${system};
      jdk = pkgs.temurin-bin-25;
    in
    {
      devShells.${system}.default = pkgs.mkShell {
        # SDK 27 gives native window chrome on current macOS. native-image links against zlib.
        buildInputs = [ pkgs.apple-sdk_27 pkgs.zlib ];
        packages = [
          jdk
          # Nucleus calls vtool for `run`. Only that tool: all of cctools would replace the linker.
          (pkgs.linkFarm "vtool" [ { name = "bin/vtool"; path = "${pkgs.cctools}/bin/vtool"; } ])
        ];
        JAVA_HOME = jdk.home;
        GRAALVM_HOME = pkgs.graalvmPackages.graalvm-ce.home;
      };
    };
}
