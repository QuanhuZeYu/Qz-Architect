package club.heiqi.qz_architect.client.ui;

import java.util.UUID;
import club.heiqi.qz_architect.client.ToolController;
import club.heiqi.uilib.ui.reactive.Observation;
import club.heiqi.uilib.ui.reactive.Owner;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.control.SceneTextField;
import club.heiqi.uilib.ui.scene.control.SceneButton;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.layout.Size;
import club.heiqi.uilib.ui.scene.node.SceneNode;
import club.heiqi.uilib.ui.scene.runtime.NodeBinding;

/** 字段草稿留在编辑状态，接受范围归工具；关闭只解绑页面，不丢弃工具草稿。 */
final class CaptureDraftEditor {
    private final ScenePageContext page;
    private final ToolController controller;
    private final UUID identity;
    private final SceneEditState[][] coordinates=new SceneEditState[2][3];
    private final SceneEditState name;
    private Observation observation;
    private final ReadableSignal<Boolean> editable;
    final SceneNode node;
    CaptureDraftEditor(ScenePageContext page,ToolController controller,ReadableSignal<Boolean> editable,Runnable leave) {
        this.page=page;this.controller=controller;this.editable=editable;identity=controller.draftId();
        Owner owner=page.scope().child();node=PanelStyle.column().own(owner);
        for(int corner=0;corner<2;corner++)for(int axis=0;axis<3;axis++)coordinates[corner][axis]=new SceneEditState(page.domain(),controller.coordinate(corner,axis));
        name=new SceneEditState(page.domain(),controller.captureName());
        for(int corner=0;corner<2;corner++){
            final int index=corner;SceneNode card=PanelStyle.card(page,node),header=PanelStyle.row(card);
            PanelStyle.accent(page,PanelStyle.cell(header),"",corner==0?PanelStyle.CORNER_A:PanelStyle.CORNER_B)
                .bind(NodeBinding.value(()->ToolText.trackedText(index==0?"corner_a":"corner_b"),SceneNode::text));
            PanelStyle.cell(header).add(SceneButton.create(page,()->ToolText.trackedText("reselect"),()->PanelStyle.theme(page,PanelStyle.ActionStyle.STANDARD,false),()->{if(!canEdit())return;controller.reselect(index);leave.run();})
                .bind(NodeBinding.value(this::canEdit,SceneNode::enabled)));
            SceneNode row=PanelStyle.row(card);
            // 窄窗与大字号只改变流向，不替换输入节点或打断组字。
            row.bind(NodeBinding.value(()->PanelStyle.panelWidth(page,55,42)<PanelStyle.em(page)*30?SceneNode.Axis.COLUMN:SceneNode.Axis.ROW,SceneNode::axis));
            for(int axis=0;axis<3;axis++){
                final int coordinateAxis=axis;SceneEditState state=coordinates[corner][axis];
                SceneNode cell=PanelStyle.cell(row);PanelStyle.text(page,cell,"XYZ".substring(axis,axis+1),true);cell.add(field(state));
                PanelStyle.text(page,cell,"",true).bind(NodeBinding.value(()->{
                    ToolText.track();SceneEditState.Snapshot snapshot=state.snapshot().get();
                    return snapshot.composing?"":controller.coordinateProblem(coordinateAxis,snapshot.text);
                },SceneNode::text));
            }
        }
        SceneNode range=PanelStyle.card(page,node);PanelStyle.text(page,range,"",false).bind(NodeBinding.value(()->{track();return controller.captureDimensions();},SceneNode::text));
        ToolText.label(page,node,"region_hint",true);
        ToolText.label(page,node,"name",true);node.add(field(name));
        PanelStyle.text(page,node,"",true).bind(NodeBinding.value(()->{
            ToolText.track();SceneEditState.Snapshot snapshot=name.snapshot().get();
            return snapshot.composing?"":controller.nameProblem(snapshot.text);
        },SceneNode::text));
        ToolText.label(page,node,"name_hint",true);
        PanelStyle.text(page,node,"",true).bind(NodeBinding.value(()->{track();return composing()?ToolText.trackedText("composing"):"";},SceneNode::text));
        observation=page.domain().observe(owner,this::track,()->{observation.refresh();persist();});observation.refresh();persist();
    }
    private SceneNode field(SceneEditState state){
        return SceneTextField.create(page,state,()->PanelStyle.theme(page,PanelStyle.ActionStyle.STANDARD,false),()->!canEdit(),submission->{
            persist();String error=state==name?controller.nameProblem(submission.text):coordinateProblem(state,submission.text);if(error.isEmpty())state.accept(submission,submission.text);else state.reject(submission,error);
        },SceneTextField.SubmitPolicy.INPUT).size(Size.fill(1),Size.natural());
    }
    private String coordinateProblem(SceneEditState state,String value){for(SceneEditState[] corner:coordinates)for(int axis=0;axis<3;axis++)if(corner[axis]==state)return controller.coordinateProblem(axis,value);throw new IllegalStateException("坐标编辑器未归属当前草稿");}
    private void track(){ToolText.track();name.snapshot().get();for(SceneEditState[] corner:coordinates)for(SceneEditState state:corner)state.snapshot().get();}
    private boolean composing(){if(name.snapshot().get().composing)return true;for(SceneEditState[] corner:coordinates)for(SceneEditState state:corner)if(state.snapshot().get().composing)return true;return false;}
    private boolean canEdit(){return editable.get()&&controller.draftCurrent(identity)&&controller.captureState()==ToolController.CaptureState.EDITING;}
    private void persist(){
        if(!controller.draftCurrent(identity)||controller.captureState()!=ToolController.CaptureState.EDITING)return;
        String[][] values=new String[2][3];for(int corner=0;corner<2;corner++)for(int axis=0;axis<3;axis++)values[corner][axis]=coordinates[corner][axis].text().get();
        controller.editCapture(identity,values,name.text().get(),composing());
    }
    String problem(){track();if(!controller.draftCurrent(identity))return ToolText.trackedText("draft_world");return controller.captureProblem();}
    boolean ready(){track();return canEdit()&&!composing()&&problem().isEmpty();}
    void requireReady(){persist();if(!ready())throw new IllegalStateException(problem().isEmpty()?ToolText.trackedText("draft_invalid"):problem());}
}
