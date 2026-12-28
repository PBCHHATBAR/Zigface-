"""
Generate synthetic YOLO training images from one 3D asset.
Run with Blender:
 blender -b --python blender_render.py -- --asset part.glb --out dataset --name part --class-id 0 --count 1200
"""
from __future__ import annotations
import argparse, math, random, sys
from pathlib import Path
import bpy
from mathutils import Vector
from bpy_extras.object_utils import world_to_camera_view

def arguments():
    argv=sys.argv[sys.argv.index("--")+1:] if "--" in sys.argv else []
    p=argparse.ArgumentParser()
    p.add_argument("--asset",required=True); p.add_argument("--out",required=True)
    p.add_argument("--name",required=True); p.add_argument("--class-id",type=int,default=0)
    p.add_argument("--count",type=int,default=1000); p.add_argument("--resolution",type=int,default=640)
    p.add_argument("--seed",type=int,default=1234); p.add_argument("--min-visible",type=float,default=0.35)
    p.add_argument("--camera-distance",type=float,default=2.4)
    return p.parse_args(argv)

def import_asset(path):
    suffix=path.suffix.lower()
    if suffix in {".glb",".gltf"}: bpy.ops.import_scene.gltf(filepath=str(path))
    elif suffix==".fbx": bpy.ops.import_scene.fbx(filepath=str(path))
    elif suffix==".obj":
        if hasattr(bpy.ops.wm,"obj_import"): bpy.ops.wm.obj_import(filepath=str(path))
        else: bpy.ops.import_scene.obj(filepath=str(path))
    elif suffix==".stl": bpy.ops.import_mesh.stl(filepath=str(path))
    elif suffix==".ply": bpy.ops.wm.ply_import(filepath=str(path))
    else: raise ValueError(f"Unsupported asset format: {suffix}")
    return [o for o in bpy.context.scene.objects if o.type=="MESH"]

def world_bounds(objects):
    pts=[o.matrix_world @ Vector(c) for o in objects for c in o.bound_box]
    if not pts: raise RuntimeError("Imported asset contains no mesh vertices.")
    lo=Vector(tuple(min(p[i] for p in pts) for i in range(3)))
    hi=Vector(tuple(max(p[i] for p in pts) for i in range(3)))
    return lo,hi

def aim(obj,target):
    obj.rotation_euler=(Vector(target)-obj.location).to_track_quat("-Z","Y").to_euler()

def add_light(name,location,energy,size):
    data=bpy.data.lights.new(name,"AREA"); data.energy=energy; data.shape="DISK"; data.size=size
    obj=bpy.data.objects.new(name,data); bpy.context.collection.objects.link(obj); obj.location=location
    return obj

def projected_bbox(scene,camera,objects):
    depsgraph=bpy.context.evaluated_depsgraph_get(); coords=[]
    for obj in objects:
        ev=obj.evaluated_get(depsgraph); mesh=ev.to_mesh()
        try:
            for vertex in mesh.vertices:
                p=world_to_camera_view(scene,camera,ev.matrix_world @ vertex.co)
                if p.z>0: coords.append((p.x,1.0-p.y))
        finally: ev.to_mesh_clear()
    if not coords: return None
    x1=max(0.0,min(p[0] for p in coords)); y1=max(0.0,min(p[1] for p in coords))
    x2=min(1.0,max(p[0] for p in coords)); y2=min(1.0,max(p[1] for p in coords))
    if x2-x1<0.003 or y2-y1<0.003: return None
    return ((x1+x2)/2,(y1+y2)/2,x2-x1,y2-y1)

def main():
    a=arguments()
    if a.count<1 or a.resolution<128 or not 0<a.min_visible<=1: raise ValueError("Invalid count, resolution or min-visible.")
    rng=random.Random(a.seed); asset=Path(a.asset).resolve(); out=Path(a.out).resolve()
    if not asset.is_file(): raise FileNotFoundError(asset)
    bpy.ops.object.select_all(action="SELECT"); bpy.ops.object.delete(use_global=False)
    meshes=import_asset(asset)
    if not meshes: raise RuntimeError("No mesh objects imported.")
    lo,hi=world_bounds(meshes); center=(lo+hi)/2; diagonal=max((hi-lo).length,0.01)
    scene=bpy.context.scene
    scene.render.engine="BLENDER_EEVEE_NEXT" if hasattr(bpy.types,"eevee") else "BLENDER_EEVEE"
    scene.render.resolution_x=a.resolution; scene.render.resolution_y=a.resolution
    scene.render.resolution_percentage=100; scene.render.image_settings.file_format="PNG"
    scene.render.image_settings.color_mode="RGB"; scene.render.film_transparent=False
    scene.view_settings.view_transform="Standard"; scene.render.image_settings.compression=18
    camdata=bpy.data.cameras.new("OSYoloCamera"); camera=bpy.data.objects.new("OSYoloCamera",camdata)
    bpy.context.collection.objects.link(camera); scene.camera=camera
    key=add_light("Key",center+Vector((diagonal,-diagonal,diagonal*1.4)),1100,diagonal)
    fill=add_light("Fill",center+Vector((-diagonal,diagonal,diagonal*.8)),650,diagonal*1.3)
    rim=add_light("Rim",center+Vector((0,diagonal,diagonal*1.5)),900,diagonal*.8)
    image_dir=out/"images"/"train"; label_dir=out/"labels"/"train"
    image_dir.mkdir(parents=True,exist_ok=True); label_dir.mkdir(parents=True,exist_ok=True)
    accepted=attempts=0; max_attempts=a.count*8
    while accepted<a.count and attempts<max_attempts:
        attempts+=1; az=rng.uniform(0,2*math.pi); el=rng.uniform(math.radians(8),math.radians(82))
        direction=Vector((math.cos(az)*math.cos(el),math.sin(az)*math.cos(el),math.sin(el)))
        camera.location=center+direction*diagonal*a.camera_distance*rng.uniform(.88,1.18)
        camera.data.lens=rng.uniform(36,58)
        aim(camera,center+Vector(tuple(rng.uniform(-.08,.08)*diagonal for _ in range(3))))
        camera.data.dof.use_dof=False
        scale=rng.uniform(.65,1.45); key.data.energy=1100*scale; fill.data.energy=650*scale; rim.data.energy=900*scale
        world=bpy.data.worlds.new("OSYoloWorld") if scene.world is None else scene.world
        scene.world=world; world.use_nodes=True; bg=world.node_tree.nodes.get("Background")
        bg.inputs["Color"].default_value=(rng.uniform(.08,.8),rng.uniform(.08,.8),rng.uniform(.08,.8),1)
        bg.inputs["Strength"].default_value=rng.uniform(.35,1.2)
        bbox=projected_bbox(scene,camera,meshes)
        if bbox is None or bbox[2]*bbox[3]<a.min_visible*.0001: continue
        stem=f"{a.name}_{accepted:06d}"; scene.render.filepath=str(image_dir/(stem+".png"))
        bpy.ops.render.render(write_still=True)
        (label_dir/(stem+".txt")).write_text(str(a.class_id)+" "+" ".join(f"{v:.6f}" for v in bbox)+"\n",encoding="utf-8")
        accepted+=1
    print(f"OS-YOLO 3D render complete: {accepted}/{a.count} images; {attempts} attempts")
    if accepted<a.count: raise RuntimeError("Requested count not reached; inspect asset/camera settings.")

if __name__=="__main__": main()
