package net.minecraftforge.client.model.obj;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

/**
 * The OBJ parser now finds field boundaries by scanning instead of splitting with a regular
 * expression. What has to stay identical is what the fields mean: runs of spaces and tabs, the four
 * spellings of a face vertex, negative indices, and a material whose name contains a space.
 */
public class ObjParserTest
{
    private static final class FakeManager implements IResourceManager
    {
        final Map<ResourceLocation, String> files = new HashMap<>();

        @Override
        public Set<String> getResourceDomains()
        {
            return Set.of("test");
        }

        @Override
        public IResource getResource(ResourceLocation location) throws IOException
        {
            final String text = this.files.get(location);

            if (text == null)
            {
                throw new FileNotFoundException(location.toString());
            }

            return new IResource()
            {
                @Override
                public ResourceLocation getResourceLocation()
                {
                    return location;
                }

                @Override
                public InputStream getInputStream()
                {
                    return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
                }

                @Override
                public boolean hasMetadata()
                {
                    return false;
                }

                @Override
                public <T extends net.minecraft.client.resources.data.IMetadataSection> T getMetadata(String sectionName)
                {
                    return null;
                }

                @Override
                public String getResourcePackName()
                {
                    return "fake";
                }

                @Override
                public void close()
                {
                }
            };
        }

        @Override
        public List<IResource> getAllResources(ResourceLocation location) throws IOException
        {
            return List.of(getResource(location));
        }
    }

    private static final String MATERIALS = String.join("\n",
        "newmtl plain",
        "Kd 0.1 0.25 0.5",
        "map_Kd -o 1 2 terrain.png",
        "");

    private static final String MODEL = String.join("\n",
        "# a comment",
        "",
        "mtllib materials.mtl",
        "o cube",
        "v  0.0 1.0   2.0",
        "v\t3.0\t4.0\t5.0",
        "v 6.0 7.0 8.0 1.0",
        "vt 0.0 0.0",
        "vt 0.25 0.75 0.5",
        "vn 0.0 0.0 1.0",
        "usemtl plain",
        "f 1/1/1 2/2/1 3/1/1",
        "f 1 2 3",
        "f 1//1 2//1 3//1",
        "f 1/1 2/1 3/1",
        "g extra",
        "f -3 -2 -1",
        "");

    private static OBJModel parse(String model) throws IOException
    {
        FakeManager manager = new FakeManager();
        ResourceLocation location = new ResourceLocation("test", "models/block/cube.obj");
        manager.files.put(location, model);
        manager.files.put(new ResourceLocation("test", "models/block/materials.mtl"), MATERIALS);

        return new OBJModel.Parser(manager.getResource(location), manager).parse();
    }

    @Test
    public void verticesSplitOnRunsOfSpacesAndTabs() throws IOException
    {
        OBJModel model = parse(MODEL);
        // "o cube" puts the faces that follow into a group named after the object.
        LinkedHashSet<OBJModel.Face> faces = model.getMatLib().getGroups().get("cube").getFaces();
        List<OBJModel.Face> list = new ArrayList<>(faces);

        OBJModel.Vertex first = list.get(0).getVertices()[0];
        Assertions.assertEquals(0.0f, first.getPos().x, 0.0);
        Assertions.assertEquals(1.0f, first.getPos().y, 0.0);
        Assertions.assertEquals(2.0f, first.getPos().z, 0.0);
        Assertions.assertEquals(1.0f, first.getPos().w, 0.0, "a vertex with three values gets w = 1");

        // The tab separated vertex is the second of the face, and keeps its fourth value.
        OBJModel.Vertex second = list.get(0).getVertices()[1];
        Assertions.assertEquals(3.0f, second.getPos().x, 0.0);
        Assertions.assertEquals(4.0f, second.getPos().y, 0.0);
        Assertions.assertEquals(5.0f, second.getPos().z, 0.0);

        // The last vertex is the only one with an explicit w.
        LinkedHashSet<OBJModel.Face> extra = model.getMatLib().getGroups().get("extra").getFaces();
        Assertions.assertEquals(6.0f, extra.iterator().next().getVertices()[0].getPos().x, 0.0);
        Assertions.assertEquals(1.0f, extra.iterator().next().getVertices()[0].getPos().w, 0.0);
    }

    @Test
    public void everyFaceVertexSpellingMeansTheSameAsBefore() throws IOException
    {
        OBJModel model = parse(MODEL);
        List<OBJModel.Face> faces = new ArrayList<>(model.getMatLib().getGroups().get("cube").getFaces());
        Assertions.assertEquals(4, faces.size());

        // f 1/1/1
        for (OBJModel.Vertex vertex : faces.get(0).getVertices())
        {
            Assertions.assertTrue(vertex.hasNormal(), "v/vt/vn has a normal");
            Assertions.assertTrue(vertex.hasTextureCoordinate(), "v/vt/vn has a texture coordinate");
        }

        // f 1     - positions only
        for (OBJModel.Vertex vertex : faces.get(1).getVertices())
        {
            Assertions.assertFalse(vertex.hasNormal());
            Assertions.assertFalse(vertex.hasTextureCoordinate());
        }

        // f 1//1  - normal, no texture coordinate
        for (OBJModel.Vertex vertex : faces.get(2).getVertices())
        {
            Assertions.assertTrue(vertex.hasNormal());
            Assertions.assertFalse(vertex.hasTextureCoordinate());
        }

        // f 1/1   - texture coordinate, no normal
        for (OBJModel.Vertex vertex : faces.get(3).getVertices())
        {
            Assertions.assertFalse(vertex.hasNormal());
            Assertions.assertTrue(vertex.hasTextureCoordinate());
        }

        // The second texture coordinate has three components; only u and v are used for bounds.
        Assertions.assertEquals(0.75f, faces.get(0).getVertices()[1].getTextureCoordinate().v, 0.0);
    }

    @Test
    public void negativeIndicesStillCountFromTheEnd() throws IOException
    {
        // The parser has always treated any negative index as "the last vertex", not as an offset.
        OBJModel model = parse(MODEL);
        OBJModel.Face face = model.getMatLib().getGroups().get("extra").getFaces().iterator().next();

        for (OBJModel.Vertex vertex : face.getVertices())
        {
            Assertions.assertEquals(6.0f, vertex.getPos().x, 0.0, "every negative index resolves to the last vertex");
        }
    }

    @Test
    public void materialNamesAndOptionsAreReadAsBefore() throws IOException
    {
        OBJModel model = parse(MODEL);
        OBJModel.Material material = model.getMatLib().getMaterial("plain");

        Assertions.assertNotNull(material);
        Assertions.assertEquals(0.25f, material.getColor().y, 1e-4, "Kd is three floats");
        Assertions.assertEquals("terrain.png", material.getTexture().getPath(), "map_Kd takes the last field");
    }

    @Test
    public void aCommandWithoutArgumentsFailsTheSameWay() throws IOException
    {
        RuntimeException error = Assertions.assertThrows(RuntimeException.class,
            () -> parse(String.join("\n", "v 0 0 0", "vt 0 0", "vn 0 0 1", "g", "f 1 1 1")));

        Assertions.assertTrue(error.getMessage().contains("line #4"),
            "the line number has to survive: " + error.getMessage());
    }
}
