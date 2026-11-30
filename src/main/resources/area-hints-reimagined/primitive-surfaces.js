(() => {
    const { Three, LineMarker } = window.BlueMap;
    const installed = Symbol.for("area-hints-reimagined.surface-extension");
    if (LineMarker.prototype[installed]) return;
    LineMarker.prototype[installed] = true;
    const meshes = new WeakMap();

    function release(marker) {
        const entry = meshes.get(marker);
        if (!entry) return;
        marker.remove(entry.mesh);
        entry.mesh.geometry.dispose();
        entry.mesh.material.dispose();
        meshes.delete(marker);
    }

    function geometry(surface) {
        switch (surface.kind) {
            case "sphere":
                return new Three.SphereGeometry(surface.radius, 64, 32);
            case "cylinder":
                if (surface.height === 0)
                    return new Three.CircleGeometry(surface.radius, 64).rotateX(-Math.PI / 2);
                return new Three.CylinderGeometry(surface.radius, surface.radius, surface.height, 64, 1, surface.open);
            case "triangles": {
                const result = new Three.BufferGeometry();
                result.setAttribute("position", new Three.Float32BufferAttribute(surface.positions, 3));
                return result;
            }
        }
    }

    function update(marker, data) {
        const surface = data.ahrSurface;
        if (!surface) { release(marker); return; }
        let entry = meshes.get(marker);
        if (!entry || entry.revision !== surface.revision) {
            release(marker);
            const meshGeometry = geometry(surface);
            if (!meshGeometry) return;
            const mesh = new Three.Mesh(meshGeometry, new Three.MeshBasicMaterial({
                side: Three.DoubleSide, transparent: true, opacity: 0x38 / 255,
                depthTest: true, depthWrite: false
            }));
            mesh.renderOrder = -2;
            mesh.raycast = () => {};
            marker.add(mesh);
            entry = {mesh, revision: surface.revision};
            meshes.set(marker, entry);
        }
        const color = data.lineColor;
        if (surface.color !== undefined) entry.mesh.material.color.setHex(surface.color);
        else entry.mesh.material.color.setRGB(color.r / 255, color.g / 255, color.b / 255, Three.SRGBColorSpace);
        entry.mesh.position.fromArray(surface.origin).sub(marker.position);
    }

    const originalUpdate = LineMarker.prototype.updateFromData;
    LineMarker.prototype.updateFromData = function(data) {
        originalUpdate.call(this, data);
        if (data.ahrSurface || meshes.has(this)) update(this, data);
    };
    const originalDispose = LineMarker.prototype.dispose;
    LineMarker.prototype.dispose = function() {
        release(this);
        originalDispose.call(this);
    };
    // A cached marker feed can arrive before the browser loads this script.
    window.bluemap.mapViewer.markers.traverse(marker => {
        if (marker instanceof LineMarker && marker._markerData?.ahrSurface) update(marker, marker._markerData);
    });
    window.bluemap.mapViewer.redraw();
})();
